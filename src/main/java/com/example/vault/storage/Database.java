package com.example.vault.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.plugin.Plugin;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class Database {
    private final HikariDataSource dataSource;

    public Database(Plugin plugin) {
        org.bukkit.configuration.file.FileConfiguration cfg = plugin.getConfig();
        String host = cfg.getString("storage.mysql.host", "localhost");
        int port = cfg.getInt("storage.mysql.port", 3306);
        String dbName = cfg.getString("storage.mysql.database", "vault");
        String params = cfg.getString("storage.mysql.params", "useSSL=false&serverTimezone=UTC");
        String user = cfg.getString("storage.mysql.user", cfg.getString("storage.mysql.username", "root"));
        String pass = cfg.getString("storage.mysql.password", "");

        String jdbcUrl = "jdbc:mysql://" + host + ":" + port + "/" + dbName +
                (params != null && !params.isEmpty() ? ("?" + params) : "");

        HikariConfig hc = new HikariConfig();
        hc.setJdbcUrl(jdbcUrl);
        hc.setUsername(user);
        hc.setPassword(pass);
        hc.setMaximumPoolSize(cfg.getInt("storage.mysql.pool.max", cfg.getInt("storage.mysql.pool_size", 10)));
        hc.setMinimumIdle(cfg.getInt("storage.mysql.pool.min_idle", 2));
        hc.setConnectionTimeout(cfg.getLong("storage.mysql.pool.connection_timeout_ms", 10000));
        hc.setIdleTimeout(cfg.getLong("storage.mysql.pool.idle_timeout_ms", 600000));
        hc.setMaxLifetime(cfg.getLong("storage.mysql.pool.max_lifetime_ms", 1800000));
        this.dataSource = new HikariDataSource(hc);
    }

    public HikariDataSource getDataSource() {
        return dataSource;
    }

    public void ensureSchema() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE IF NOT EXISTS vault_balances (" +
                        "uuid CHAR(36) NOT NULL PRIMARY KEY," +
                        "balance DECIMAL(19,4) NOT NULL DEFAULT 0" +
                        ")");
            }
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE IF NOT EXISTS vault_world_balances (" +
                        "world_name VARCHAR(64) NOT NULL," +
                        "uuid CHAR(36) NOT NULL," +
                        "balance DECIMAL(19,4) NOT NULL DEFAULT 0," +
                        "PRIMARY KEY (world_name, uuid)" +
                        ")");
            }
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE IF NOT EXISTS vault_charge_requests (" +
                        "id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY," +
                        "recipient VARCHAR(16) NOT NULL," +
                        "sender VARCHAR(16) NOT NULL," +
                        "amount DECIMAL(19,4) NOT NULL," +
                        "created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP" +
                        ")");
                // Index para búsquedas rápidas por recipient
                try {
                    try (Statement st2 = c.createStatement()) {
                        st2.execute("CREATE INDEX IF NOT EXISTS idx_vcr_recipient ON vault_charge_requests(recipient)");
                    }
                } catch (SQLException ignore) { /* MySQL versiones antiguas no soportan IF NOT EXISTS en índices */ }
            }
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE IF NOT EXISTS vault_transactions (" +
                        "id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY," +
                        "tx_id VARCHAR(64) NOT NULL UNIQUE KEY," +
                        "serial BIGINT NOT NULL UNIQUE KEY," +
                        "ts TIMESTAMP NOT NULL," +
                        "tx_type VARCHAR(32) NOT NULL," +
                        "currency_id VARCHAR(32) NOT NULL DEFAULT 'default'," +
                        "from_uuid CHAR(36)," +
                        "to_uuid CHAR(36)," +
                        "amount DECIMAL(19,4) NOT NULL," +
                        "world_name VARCHAR(64)," +
                        "metadata_json TEXT" +
                        ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
                try {
                    try (Statement st2 = c.createStatement()) {
                        st2.execute("CREATE INDEX IF NOT EXISTS idx_vt_from ON vault_transactions(from_uuid)");
                    }
                } catch (SQLException ignore) {}
                try {
                    try (Statement st2 = c.createStatement()) {
                        st2.execute("CREATE INDEX IF NOT EXISTS idx_vt_to ON vault_transactions(to_uuid)");
                    }
                } catch (SQLException ignore) {}
                try {
                    try (Statement st2 = c.createStatement()) {
                        st2.execute("CREATE INDEX IF NOT EXISTS idx_vt_ts ON vault_transactions(ts)");
                    }
                } catch (SQLException ignore) {}
                try {
                    try (Statement st2 = c.createStatement()) {
                        st2.execute("CREATE INDEX IF NOT EXISTS idx_vt_currency ON vault_transactions(currency_id)");
                    }
                } catch (SQLException ignore) {}
            }
            // Cross-server write queue: lobby (slave) enqueues; earth (primary) executes.
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE IF NOT EXISTS vault_rpc_queue (" +
                        "id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY," +
                        "request_id VARCHAR(64) NOT NULL UNIQUE," +
                        "op VARCHAR(32) NOT NULL," +
                        "player_uuid CHAR(36) NOT NULL," +
                        "world_name VARCHAR(64) NULL," +
                        "amount DECIMAL(19,4) NOT NULL DEFAULT 0," +
                        "status VARCHAR(16) NOT NULL DEFAULT 'PENDING'," +
                        "source_server VARCHAR(64) NULL," +
                        "error_message VARCHAR(255) NULL," +
                        "result_balance DECIMAL(19,4) NULL," +
                        "created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP," +
                        "updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP," +
                        "INDEX idx_vrpc_status_id (status, id)" +
                        ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            }
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE IF NOT EXISTS vault_rpc_heartbeat (" +
                        "server_role VARCHAR(32) NOT NULL PRIMARY KEY," +
                        "server_name VARCHAR(64) NULL," +
                        "updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP" +
                        ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            }
        }
    }

    public List<Long> listPendingRpcIds(int limit) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id FROM vault_rpc_queue WHERE status = 'PENDING' ORDER BY id ASC LIMIT ?")) {
            ps.setInt(1, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) ids.add(rs.getLong(1));
            }
        }
        return ids;
    }

    public boolean claimRpc(long id) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE vault_rpc_queue SET status = 'PROCESSING', updated_at = CURRENT_TIMESTAMP " +
                             "WHERE id = ? AND status = 'PENDING'")) {
            ps.setLong(1, id);
            return ps.executeUpdate() == 1;
        }
    }

    public RpcRequest loadRpc(long id) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id, request_id, op, player_uuid, world_name, amount, status, source_server " +
                             "FROM vault_rpc_queue WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                RpcRequest r = new RpcRequest();
                r.id = rs.getLong("id");
                r.requestId = rs.getString("request_id");
                r.op = rs.getString("op");
                r.playerUuid = UUID.fromString(rs.getString("player_uuid"));
                r.worldName = rs.getString("world_name");
                r.amount = rs.getBigDecimal("amount").doubleValue();
                r.status = rs.getString("status");
                r.sourceServer = rs.getString("source_server");
                return r;
            }
        }
    }

    public void completeRpc(long id, boolean success, Double resultBalance, String errorMessage) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE vault_rpc_queue SET status = ?, result_balance = ?, error_message = ?, " +
                             "updated_at = CURRENT_TIMESTAMP WHERE id = ?")) {
            ps.setString(1, success ? "DONE" : "FAILED");
            if (resultBalance == null) ps.setNull(2, Types.DECIMAL);
            else ps.setBigDecimal(2, java.math.BigDecimal.valueOf(resultBalance));
            ps.setString(3, errorMessage);
            ps.setLong(4, id);
            ps.executeUpdate();
        }
    }

    public void upsertPrimaryHeartbeat(String serverName) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO vault_rpc_heartbeat (server_role, server_name, updated_at) VALUES ('PRIMARY', ?, CURRENT_TIMESTAMP) " +
                             "ON DUPLICATE KEY UPDATE server_name = VALUES(server_name), updated_at = CURRENT_TIMESTAMP")) {
            ps.setString(1, serverName);
            ps.executeUpdate();
        }
    }

    public static final class RpcRequest {
        public long id;
        public String requestId;
        public String op;
        public UUID playerUuid;
        public String worldName;
        public double amount;
        public String status;
        public String sourceServer;
    }

    public Map<UUID, Double> loadAllBalances() throws SQLException {
        Map<UUID, Double> out = new HashMap<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT uuid, balance FROM vault_balances")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    try {
                        UUID uuid = UUID.fromString(rs.getString(1));
                        double bal = rs.getBigDecimal(2).doubleValue();
                        out.put(uuid, bal);
                    } catch (IllegalArgumentException ignored) {}
                }
            }
        }
        return out;
    }

    public Map<String, Map<UUID, Double>> loadAllWorldBalances() throws SQLException {
        Map<String, Map<UUID, Double>> out = new HashMap<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT world_name, uuid, balance FROM vault_world_balances")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    try {
                        String worldName = rs.getString(1);
                        UUID uuid = UUID.fromString(rs.getString(2));
                        double bal = rs.getBigDecimal(3).doubleValue();
                        if (worldName == null || worldName.trim().isEmpty()) continue;
                        out.computeIfAbsent(worldName, ignored -> new HashMap<>()).put(uuid, bal);
                    } catch (IllegalArgumentException ignored) {}
                }
            }
        }
        return out;
    }

    public void clearAllBalances() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            try (Statement st = c.createStatement()) {
                st.executeUpdate("DELETE FROM vault_balances");
            }
            try (Statement st = c.createStatement()) {
                st.executeUpdate("DELETE FROM vault_world_balances");
            }
        }
    }

    public void saveBalances(Map<UUID, Double> balances) throws SQLException {
        if (balances == null || balances.isEmpty()) return;
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO vault_balances (uuid, balance) VALUES (?, ?) " +
                             "ON DUPLICATE KEY UPDATE balance = VALUES(balance)")) {
            for (Map.Entry<UUID, Double> e : balances.entrySet()) {
                ps.setString(1, e.getKey().toString());
                ps.setBigDecimal(2, java.math.BigDecimal.valueOf(e.getValue()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    public void saveAllBalances(Map<UUID, Double> balances) throws SQLException {
        saveBalances(balances);
    }

    public void saveWorldBalances(Map<String, Map<UUID, Double>> balancesByWorld) throws SQLException {
        if (balancesByWorld == null || balancesByWorld.isEmpty()) return;
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO vault_world_balances (world_name, uuid, balance) VALUES (?, ?, ?) " +
                             "ON DUPLICATE KEY UPDATE balance = VALUES(balance)")) {
            for (Map.Entry<String, Map<UUID, Double>> worldEntry : balancesByWorld.entrySet()) {
                String worldName = worldEntry.getKey();
                if (worldName == null || worldName.trim().isEmpty() || worldEntry.getValue() == null) continue;
                for (Map.Entry<UUID, Double> entry : worldEntry.getValue().entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null) continue;
                    ps.setString(1, worldName);
                    ps.setString(2, entry.getKey().toString());
                    ps.setBigDecimal(3, java.math.BigDecimal.valueOf(entry.getValue()));
                    ps.addBatch();
                }
            }
            ps.executeBatch();
        }
    }

    public void saveAllWorldBalances(Map<String, Map<UUID, Double>> balancesByWorld) throws SQLException {
        saveWorldBalances(balancesByWorld);
    }

    public static class ChargeRequest {
        public final String sender;
        public final double amount;
        public ChargeRequest(String sender, double amount) {
            this.sender = sender; this.amount = amount;
        }
    }

    public void addChargeRequest(String recipient, String sender, double amount) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO vault_charge_requests (recipient, sender, amount) VALUES (?, ?, ?)")) {
            ps.setString(1, recipient);
            ps.setString(2, sender);
            ps.setBigDecimal(3, java.math.BigDecimal.valueOf(amount));
            ps.executeUpdate();
        }
    }

    public java.util.List<ChargeRequest> fetchAndDeletePendingRequests(String recipient, int limit) throws SQLException {
        java.util.List<ChargeRequest> list = new ArrayList<>();
        java.util.List<Long> ids = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id, sender, amount FROM vault_charge_requests WHERE recipient = ? ORDER BY id ASC LIMIT ?")) {
            ps.setString(1, recipient);
            ps.setInt(2, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                    list.add(new ChargeRequest(rs.getString(2), rs.getBigDecimal(3).doubleValue()));
                }
            }
        }
        if (!ids.isEmpty()) {
            try (Connection c = dataSource.getConnection();
                 PreparedStatement ps = c.prepareStatement("DELETE FROM vault_charge_requests WHERE id = ?")) {
                for (Long id : ids) {
                    ps.setLong(1, id);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }
        return list;
    }

    public void close() {
        try {
            if (dataSource != null) dataSource.close();
        } catch (Exception ignored) {}
    }
}

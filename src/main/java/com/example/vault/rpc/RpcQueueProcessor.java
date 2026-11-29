package com.example.vault.rpc;

import com.example.vault.economy.SimpleEconomy;
import com.example.vault.storage.Database;
import com.example.vault.transactions.TxType;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.List;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Earth (primary) side: polls {@code vault_rpc_queue} for lobby write requests,
 * applies them through {@link SimpleEconomy}, flushes MySQL, then marks DONE/FAILED.
 */
public final class RpcQueueProcessor {
    private final Plugin plugin;
    private final Database database;
    private final SimpleEconomy economy;
    private volatile BukkitTask pollTask;
    private volatile BukkitTask heartbeatTask;

    public RpcQueueProcessor(Plugin plugin, Database database, SimpleEconomy economy) {
        this.plugin = plugin;
        this.database = database;
        this.economy = economy;
    }

    public void start() {
        stop();
        if (!plugin.getConfig().getBoolean("rpc.enabled", true)) {
            plugin.getLogger().info("RPC queue processor disabled (rpc.enabled=false).");
            return;
        }
        long pollTicks = Math.max(1L, plugin.getConfig().getLong("rpc.poll_ticks", 10L));
        pollTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::pollOnce, pollTicks, pollTicks);
        heartbeatTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::heartbeat, 20L, 100L);
        plugin.getLogger().info("RPC queue processor started (lobby write forwarding).");
    }

    public void stop() {
        if (pollTask != null) {
            try { pollTask.cancel(); } catch (Throwable ignored) {}
            pollTask = null;
        }
        if (heartbeatTask != null) {
            try { heartbeatTask.cancel(); } catch (Throwable ignored) {}
            heartbeatTask = null;
        }
    }

    private void heartbeat() {
        try {
            String name = plugin.getConfig().getString("rpc.server_name", plugin.getServer().getName());
            database.upsertPrimaryHeartbeat(name);
        } catch (Throwable t) {
            plugin.getLogger().log(Level.FINE, "RPC heartbeat failed: " + t.getMessage(), t);
        }
    }

    private void pollOnce() {
        try {
            int batch = Math.max(1, plugin.getConfig().getInt("rpc.batch_size", 20));
            List<Long> ids = database.listPendingRpcIds(batch);
            for (Long id : ids) {
                if (id == null) continue;
                if (!database.claimRpc(id)) continue;
                Database.RpcRequest req = database.loadRpc(id);
                if (req == null) continue;
                Bukkit.getScheduler().runTask(plugin, () -> processOnMain(req));
            }
        } catch (Throwable t) {
            plugin.getLogger().warning("RPC poll failed: " + t.getMessage());
        }
    }

    private void processOnMain(Database.RpcRequest req) {
        try {
            OfflinePlayer player = Bukkit.getOfflinePlayer(req.playerUuid);
            economy.createPlayerAccount(player);
            String op = req.op == null ? "" : req.op.trim().toUpperCase();
            EconomyResponse resp;
            String world = (req.worldName == null || req.worldName.trim().isEmpty()) ? null : req.worldName.trim();
            switch (op) {
                case "DEPOSIT" -> {
                    if (world != null) {
                        resp = economy.depositPlayer(player, world, req.amount);
                    } else {
                        resp = economy.depositPlayer(economy.getDefaultCurrencyId(), player, req.amount,
                                TxType.DEPOSIT, "rpc from " + nullToEmpty(req.sourceServer));
                    }
                }
                case "WITHDRAW" -> {
                    if (world != null) {
                        resp = economy.withdrawPlayer(player, world, req.amount);
                    } else {
                        resp = economy.withdrawPlayer(economy.getDefaultCurrencyId(), player, req.amount,
                                TxType.WITHDRAW, "rpc from " + nullToEmpty(req.sourceServer));
                    }
                }
                case "CREATE_ACCOUNT" -> {
                    boolean ok = economy.createPlayerAccount(player);
                    resp = new EconomyResponse(0.0, economy.getBalance(player),
                            ok ? EconomyResponse.ResponseType.SUCCESS : EconomyResponse.ResponseType.FAILURE,
                            ok ? "" : "create account failed");
                }
                default -> resp = new EconomyResponse(0.0, 0.0, EconomyResponse.ResponseType.FAILURE, "Unknown op: " + op);
            }

            // Ensure lobby MySQL reads see the new balance before DONE is visible.
            economy.flushDatabaseNow();

            boolean ok = resp != null && resp.transactionSuccess();
            Double bal = resp != null ? resp.balance : null;
            String err = ok ? null : (resp != null && resp.errorMessage != null ? resp.errorMessage : "failed");
            try {
                database.completeRpc(req.id, ok, bal, err);
            } catch (Exception ex) {
                plugin.getLogger().severe("Failed to complete RPC #" + req.id + ": " + ex.getMessage());
            }
        } catch (Throwable t) {
            plugin.getLogger().log(Level.SEVERE, "RPC process failed for #" + req.id, t);
            try {
                database.completeRpc(req.id, false, null, t.getMessage());
            } catch (Exception ignored) {}
        }
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}

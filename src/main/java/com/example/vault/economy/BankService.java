package com.example.vault.economy;

import com.example.vault.loans.Loan;
import com.example.vault.loans.LoanService;
import com.example.vault.loans.LoanStatus;
import com.example.vault.transactions.TxRecord;
import com.example.vault.transactions.TxType;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.logging.Level;

public final class BankService {
    private final Plugin plugin;
    private final SimpleEconomy economy;
    private final File file;
    private final ConcurrentMap<UUID, Double> bankBalances = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Double> teamBankBalances = new ConcurrentHashMap<>();
    private volatile org.bukkit.scheduler.BukkitTask schedulerTask;
    private volatile long lastInterestAtMs;
    private volatile long lastTaxAtMs;

    public BankService(Plugin plugin, SimpleEconomy economy) {
        this.plugin = plugin;
        this.economy = economy;
        this.file = new File(plugin.getDataFolder(), "bank_balances.yml");
        load();
    }

    public void load() {
        bankBalances.clear();
        teamBankBalances.clear();
        lastInterestAtMs = 0L;
        lastTaxAtMs = 0L;
        if (!file.exists()) return;
        try {
            YamlConfiguration cfg = YamlConfiguration.loadConfiguration(file);
            ConfigurationSection sec = cfg.getConfigurationSection("balances");
            if (sec != null) {
                for (String k : sec.getKeys(false)) {
                    try {
                        UUID u = UUID.fromString(k);
                        bankBalances.put(u, sanitize(sec.getDouble(k, 0.0)));
                    } catch (IllegalArgumentException ignored) {}
                }
            }
            ConfigurationSection teams = cfg.getConfigurationSection("teams");
            if (teams != null) {
                for (String tid : teams.getKeys(false)) {
                    try {
                        teamBankBalances.put(tid, sanitize(teams.getDouble(tid, 0.0)));
                    } catch (Exception ignored) {}
                }
            }
            lastInterestAtMs = Math.max(0L, cfg.getLong("meta.last_interest_at_ms", 0L));
            lastTaxAtMs = Math.max(0L, cfg.getLong("meta.last_tax_at_ms", 0L));
        } catch (Throwable t) {
            plugin.getLogger().warning("Failed to load bank_balances.yml: " + t.getMessage());
        }
    }

    public void save() {
        synchronized (this) {
            YamlConfiguration cfg = new YamlConfiguration();
            for (Map.Entry<UUID, Double> e : bankBalances.entrySet()) {
                cfg.set("balances." + e.getKey(), e.getValue());
            }
            for (Map.Entry<String, Double> e : teamBankBalances.entrySet()) {
                cfg.set("teams." + e.getKey(), e.getValue());
            }
            cfg.set("meta.last_interest_at_ms", lastInterestAtMs);
            cfg.set("meta.last_tax_at_ms", lastTaxAtMs);
            try { cfg.save(file); } catch (IOException ex) {
                plugin.getLogger().warning("Failed to save bank_balances.yml: " + ex.getMessage());
            }
        }
    }

    private double sanitize(double v) { return Double.isFinite(v) ? v : 0.0; }

    public double getBankBalance(UUID uuid) {
        Double v = bankBalances.get(uuid);
        return v == null ? 0.0 : sanitize(v);
    }

    public boolean depositBank(UUID uuid, double amount) {
        String cid = economy.getDefaultCurrencyId();
        OfflinePlayer p = Bukkit.getOfflinePlayer(uuid);
        if (!Double.isFinite(amount) || amount <= 0) return false;
        EconomyResponse r = economy.withdrawPlayer(cid, p, amount, TxType.BANK_DEPOSIT, "bank deposit");
        if (!r.transactionSuccess()) return false;
        bankBalances.merge(uuid, amount, (a, b) -> sanitize(a + b));
        save();
        return true;
    }

    public boolean withdrawBank(UUID uuid, double amount) {
        String cid = economy.getDefaultCurrencyId();
        OfflinePlayer p = Bukkit.getOfflinePlayer(uuid);
        if (!Double.isFinite(amount) || amount <= 0) return false;
        double bal = getBankBalance(uuid);
        if (bal + 1.0E-4 < amount) return false;
        EconomyResponse r = economy.depositPlayer(cid, p, amount, TxType.BANK_WITHDRAW, "bank withdraw");
        if (!r.transactionSuccess()) return false;
        bankBalances.merge(uuid, -amount, (a, b) -> sanitize(a + b));
        save();
        return true;
    }

    /**
     * Remove up to {@code amount} from the bank without depositing to the wallet
     * (used for loan-default clawback). Returns the amount actually seized.
     */
    public double seizeBank(UUID uuid, double amount) {
        if (uuid == null || !Double.isFinite(amount) || amount <= 0) return 0.0;
        double bal = getBankBalance(uuid);
        double take = Math.min(bal, amount);
        if (take <= 0) return 0.0;
        bankBalances.merge(uuid, -take, (a, b) -> sanitize(a + b));
        save();
        if (economy.getTransactionLogService() != null) {
            try {
                TxRecord.Builder b = TxRecord.builder()
                        .txType(TxType.LOAN_DEFAULT)
                        .currencyId(economy.getDefaultCurrencyId())
                        .amount(take)
                        .fromUuid(uuid)
                        .toUuid(uuid)
                        .putMeta("bank_seize", "true")
                        .putMeta("bank_after", String.valueOf(getBankBalance(uuid)));
                economy.getTransactionLogService().record(b);
            } catch (Throwable ignored) {}
        }
        return take;
    }

    public boolean isInterestEnabled() {
        return plugin.getConfig().getBoolean("bank.interest.enabled", true);
    }

    public boolean isTaxEnabled() {
        return plugin.getConfig().getBoolean("bank.tax.enabled", false);
    }

    /** Positive minutes from config; tolerates int/long/double YAML values. */
    public long interestEveryMinutes() {
        return positiveMinutes("bank.interest.every_minutes", 1440L);
    }

    public long taxEveryMinutes() {
        return positiveMinutes("bank.tax.every_minutes", 180L);
    }

    private long positiveMinutes(String path, long fallback) {
        Object raw = plugin.getConfig().get(path);
        long v = fallback;
        if (raw instanceof Number) {
            v = Math.round(((Number) raw).doubleValue());
        } else if (raw != null) {
            try { v = Math.round(Double.parseDouble(raw.toString().trim())); } catch (Exception ignored) {}
        }
        return Math.max(1L, v);
    }

    /**
     * Balance that currently earns interest: bank funds minus any unpaid loan remaining.
     * Prevents borrow → deposit → earn more than you repay.
     */
    public double getInterestEligibleBalance(UUID uuid) {
        double bal = Math.max(0.0, getBankBalance(uuid));
        double owed = getActiveLoanRemaining(uuid);
        return Math.max(0.0, bal - owed);
    }

    private double getActiveLoanRemaining(UUID uuid) {
        if (uuid == null || !(plugin instanceof com.example.vault.VaultPlugin)) return 0.0;
        try {
            LoanService loans = ((com.example.vault.VaultPlugin) plugin).getLoanService();
            if (loans == null) return 0.0;
            Loan loan = loans.getLoan(uuid);
            if (loan == null) return 0.0;
            if (loan.getStatus() != LoanStatus.ACTIVE && loan.getStatus() != LoanStatus.DEFAULTED) return 0.0;
            return Math.max(0.0, sanitize(loan.getRemaining()));
        } catch (Throwable t) {
            return 0.0;
        }
    }

    public void start() {
        stop();
        long now = System.currentTimeMillis();
        // First boot / missing meta: start the clock now (do not backfill historical periods).
        if (lastInterestAtMs <= 0L) lastInterestAtMs = now;
        if (lastTaxAtMs <= 0L) lastTaxAtMs = now;

        // Poll frequently; wall-clock gates decide when a period has actually elapsed.
        long pollTicks = Math.max(20L, plugin.getConfig().getLong("bank.scheduler_poll_ticks", 20L * 30L));
        schedulerTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::tickSchedulers, pollTicks, pollTicks);
        plugin.getLogger().info("Bank scheduler started (wall-clock interest/tax). Interest every "
                + interestEveryMinutes() + "m, tax every " + taxEveryMinutes() + "m.");
    }

    public void stop() {
        if (schedulerTask != null) {
            try { schedulerTask.cancel(); } catch (Throwable ignored) {}
            schedulerTask = null;
        }
    }

    private void tickSchedulers() {
        try {
            long now = System.currentTimeMillis();
            if (isInterestEnabled()) {
                double pct = plugin.getConfig().getDouble("bank.interest.percent_per_period", 0.5);
                long everyMin = interestEveryMinutes();
                if (pct > 0 && everyMin > 0) {
                    long periodMs = everyMin * 60_000L;
                    maybeApplyInterest(now, periodMs, pct);
                }
            }
            if (isTaxEnabled()) {
                double pct = plugin.getConfig().getDouble("bank.tax.percent_per_period", 0.0);
                long everyMin = taxEveryMinutes();
                double threshold = plugin.getConfig().getDouble("bank.tax.threshold", 1000000.0);
                if (pct > 0 && everyMin > 0) {
                    long periodMs = everyMin * 60_000L;
                    maybeApplyTax(now, periodMs, pct, threshold);
                }
            }
        } catch (Throwable t) {
            plugin.getLogger().log(Level.WARNING, "Bank scheduler tick failed: " + t.getMessage(), t);
        }
    }

    private void maybeApplyInterest(long now, long periodMs, double percentPerPeriod) {
        synchronized (this) {
            if (lastInterestAtMs <= 0L) {
                lastInterestAtMs = now;
                save();
                return;
            }
            long elapsed = now - lastInterestAtMs;
            if (elapsed < periodMs) return;

            // Default 1 so a payout matches the GUI "next interest" line.
            // Higher values compound missed periods after downtime (can exceed the GUI preview).
            int maxCatchUp = Math.max(1, plugin.getConfig().getInt("bank.interest.max_catch_up_periods", 1));
            int periods = (int) Math.min(maxCatchUp, elapsed / periodMs);
            if (periods <= 0) return;

            applyInterestUnlocked(percentPerPeriod, periods);
            // Advance by whole periods only (keeps cadence stable across lag / restarts).
            // If max_catch_up is 1 after long downtime, skip leftover elapsed so we don't
            // immediately pay again on the next poll — next due is one full period from now.
            if (periods < (elapsed / periodMs) && periods == maxCatchUp) {
                lastInterestAtMs = now;
            } else {
                lastInterestAtMs += (long) periods * periodMs;
                if (lastInterestAtMs > now) lastInterestAtMs = now;
            }
            save();
        }
    }

    private void maybeApplyTax(long now, long periodMs, double percentPerPeriod, double threshold) {
        synchronized (this) {
            if (lastTaxAtMs <= 0L) {
                lastTaxAtMs = now;
                save();
                return;
            }
            long elapsed = now - lastTaxAtMs;
            if (elapsed < periodMs) return;

            int maxCatchUp = Math.max(1, plugin.getConfig().getInt("bank.tax.max_catch_up_periods", 1));
            int periods = (int) Math.min(maxCatchUp, elapsed / periodMs);
            if (periods <= 0) return;

            for (int i = 0; i < periods; i++) {
                applyTaxOnceUnlocked(percentPerPeriod, threshold);
            }
            if (periods < (elapsed / periodMs) && periods == maxCatchUp) {
                lastTaxAtMs = now;
            } else {
                lastTaxAtMs += (long) periods * periodMs;
                if (lastTaxAtMs > now) lastTaxAtMs = now;
            }
            save();
        }
    }

    /**
     * Apply {@code periods} interest periods.
     * periods == 1 → credit = eligible * rate (same formula as the GUI).
     * periods  > 1 → compounded: eligible * ((1+r)^n - 1).
     * Must be called while holding {@code synchronized (this)}.
     */
    private void applyInterestUnlocked(double percentPerPeriod, int periods) {
        if (percentPerPeriod <= 0 || periods <= 0) return;
        double rate = percentPerPeriod / 100.0;
        double growth = periods == 1
                ? rate
                : Math.pow(1.0 + rate, periods) - 1.0;
        if (!(growth > 0) || !Double.isFinite(growth)) return;

        String cid = economy.getDefaultCurrencyId();
        Map<UUID, Double> toCredit = new HashMap<>();
        for (Map.Entry<UUID, Double> e : bankBalances.entrySet()) {
            double bal = sanitize(e.getValue());
            if (bal <= 0) continue;
            double eligible = Math.max(0.0, bal - getActiveLoanRemaining(e.getKey()));
            if (eligible <= 0) continue;
            double interest = sanitize(eligible * growth);
            if (interest <= 0) continue;
            toCredit.put(e.getKey(), interest);
        }
        if (toCredit.isEmpty()) return;

        for (Map.Entry<UUID, Double> e : toCredit.entrySet()) {
            bankBalances.merge(e.getKey(), e.getValue(), (a, b) -> sanitize(a + b));
            com.example.vault.transactions.TransactionLogService tx = economy.getTransactionLogService();
            if (tx != null) {
                try {
                    TxRecord.Builder b = TxRecord.builder()
                            .txType(TxType.INTEREST).currencyId(cid).amount(e.getValue())
                            .toUuid(e.getKey())
                            .putMeta("bank_balance_after", String.valueOf(getBankBalance(e.getKey())))
                            .putMeta("periods", String.valueOf(periods))
                            .putMeta("percent_per_period", String.valueOf(percentPerPeriod));
                    tx.record(b);
                } catch (Throwable ignored) {}
            }
        }
        plugin.getLogger().info("Applied bank interest for " + periods + " period(s) to "
                + toCredit.size() + " account(s) at " + percentPerPeriod + "% each.");
    }

    /** Must be called while holding {@code synchronized (this)}. */
    private void applyTaxOnceUnlocked(double percentPerPeriod, double threshold) {
        if (percentPerPeriod <= 0) return;
        double rate = percentPerPeriod / 100.0;
        String cid = economy.getDefaultCurrencyId();
        Map<UUID, Double> toTax = new LinkedHashMap<>();
        for (Map.Entry<UUID, Double> e : bankBalances.entrySet()) {
            double bal = sanitize(e.getValue());
            if (bal <= threshold) continue;
            double taxable = bal - threshold;
            double tax = sanitize(taxable * rate);
            if (tax <= 0) continue;
            toTax.put(e.getKey(), tax);
        }
        if (toTax.isEmpty()) return;
        for (Map.Entry<UUID, Double> e : toTax.entrySet()) {
            bankBalances.merge(e.getKey(), -e.getValue(), (a, b) -> sanitize(Math.max(0.0, a + b)));
            com.example.vault.transactions.TransactionLogService tx = economy.getTransactionLogService();
            if (tx != null) {
                try {
                    TxRecord.Builder b = TxRecord.builder()
                            .txType(TxType.TAX).currencyId(cid).amount(e.getValue())
                            .fromUuid(e.getKey()).putMeta("bank_balance_after",
                                    String.valueOf(getBankBalance(e.getKey())));
                    tx.record(b);
                } catch (Throwable ignored) {}
            }
        }
    }
}

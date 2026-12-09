<p align="center">
  <a href="https://globeworks.uk">
    <img src="https://globeworks.uk/images/globeworks.png" alt="Globeworks" width="280">
  </a>
</p>

# GlobeworksVault2.0

Vault economy plugin maintained by [Globeworks](https://globeworks.uk) for Paper/Spigot networks.

This is a **fork and continued build** of [shalom25/Vault2.0](https://github.com/shalom25/Vault2.0). Upstream provided the core economy, bank, loans, placeholders, and menus. GlobeworksVault2.0 keeps that foundation and adds production hardening plus first-class **multi-server** support.

**Upstream / original project:** [https://github.com/shalom25/Vault2.0](https://github.com/shalom25/Vault2.0)

---

## What’s different in this build

Relative to the original Vault2.0 fork, this repo focuses on:

- **Multi-server economy** — MySQL RPC queue + heartbeat so one primary (earth) owns writes while other servers can share balances via the companion plugin
- **Bank interest fixes** — wall-clock periods, catch-up capped so payouts match the GUI preview, unpaid loan balances excluded from earning interest
- **Loan hardening** — configurable loan interest fee, stronger default / clawback behaviour, admin permission fixes (e.g. reset balances)
- **Build defaults** — `mvn package` builds the modern (Java 21 / Paper 1.21.x) profile by default; use `-Plegacy` for Java 17 / 1.8.8 API
- Ongoing bugfixes and ops-oriented config (Hikari timeouts, clearer messaging, etc.)

For secondary / lobby servers, use the companion plugin — do **not** install this primary jar on every server.

**Companion (multi-server):** [GlobeworksVault2.0_Slave](https://github.com/dpembo/GlobeworksVault2.0_Slave)  
(`Vault2Slave` — reads MySQL balances, forwards deposit/withdraw to this primary via `vault_rpc_queue`)

| Role | Plugin | Behaviour |
|------|--------|-----------|
| **Primary** | **This plugin** | Full economy; owns writes; processes RPC queue |
| **Secondary** | [Vault2Slave](https://github.com/dpembo/GlobeworksVault2.0_Slave) | Shared MySQL reads; RPC writes to primary |

Requirements for multi-server: shared MySQL, `storage.use_mysql: true`, and `rpc.enabled: true` on the primary (defaults on).

---

## What is Vault2.0?

An economy plugin that registers a Bukkit **Economy** service compatible with the Vault API, so shops, ranks, and other plugins can use money without depending on the original `Vault.jar`. Includes menus, pay/charge flows, loans, bank + interest/tax, and safe config/message reloads.

---

## ❗ IMPORTANT

> **Do NOT run this plugin alongside the original Vault.jar (same plugin name). Remove Vault.jar before starting.**  
> **Do NOT install this primary jar and Vault2Slave on the same server.**

---

## ✨ Features

- Internal economy with persistence (file storage; optional MySQL)
- `/pay` with GUI and per-player submenu (pay, charge, view balance, loans)
- Loans with GUI wizard (amounts via chat)
- Defaulted effects configurable when a loan defaults
- `/vault` main menu (Pay / Loan / Settings / Reload / Update)
- Safe reload: `/vault reload` updates config + messages without wiping your values
- Multi-language messages
- Transaction history GUI
- Physical money notes
- Offline pay queue
- Multi-currency support
- Bank + interest + tax
- Clan / team vault accounts
- Discord webhook hooks
- Cross-server RPC for [Vault2Slave](https://github.com/dpembo/GlobeworksVault2.0_Slave)

---

## 🚀 Installation

1. Build or download the jar and place it in `plugins/`.
2. Start once to generate `config.yml` and message files.
3. For networks: enable MySQL on the primary, then install [Vault2Slave](https://github.com/dpembo/GlobeworksVault2.0_Slave) on lobby/secondary servers pointed at the **same** database.

### Build

```bash
mvn -DskipTests package
# default = modern (Java 21) → target-java21/vault-2.1.2-java21.jar

mvn -Plegacy -DskipTests package
# Java 17 / older API → target-java17/vault-2.1.2-java17.jar
```

---

## 🎮 Interactive Menu

1. **Pay** — send money to a player  
2. **Balance** — show the player's money  
3. **Charge** — interactive charge request  
4. **Bank** — deposit/withdraw, view interest and tax  

---

## 💸 Loan System

Players can request loans, manage payments, and view status via `/loan` or the vault menu. Installments can be collected automatically; missed payments can default with configurable effects and clawback.

This Globeworks build adds a configurable **loan interest fee** (`loans.interest_percent`) and excludes unpaid loan remaining from **bank interest**, so borrow → bank deposit is not a free money loop.

---

## 📝 Commands

<details>
<summary>Click to view all Commands</summary>

### Main Commands
```
/balance | /bal | /dinero      -> Show your current balance
/pay | /pagar                   -> Send money to another player (GUI or command)
/loan | /prestamo               -> Open the loan menu GUI
/vaultop                        -> Show top players with the most money
/vault | /v | /cofre | /vault2  -> Vault menu / admin command
```

### /vault Subcommands
```
/vault [main menu]              -> Open the main vault menu
/vault reload                   -> Reload config + messages and add missing sections
/vault update                   -> Check for updates
/vault resetbalances confirm    -> Wipe ALL balances (confirm required; admin)
/vault loan request|pay|status  -> Loan management
/vault top [page]               -> Top richest players
/vault withdraw <amount>        -> Withdraw physical banknotes (HMAC signed)
/vault history                  -> Open transaction history GUI
/vault offlinepay list|refund   -> Manage pending offline payments
/vault bank                     -> Open bank system (see below)
```

### /vault bank Subcommands
```
/vault bank menu|gui|open       -> Open the bank GUI menu
/vault bank balance|bal         -> Show your bank balance
/vault bank deposit|dep <amount>      -> Deposit money into the bank
/vault bank withdraw|with|wd <amount> -> Withdraw money from the bank
/vault bank top [page]          -> Top bank balance rankings
```

### Admin /eco Command
```
/eco give|add <player> <amount>    -> Add money to a player
/eco take|remove <player> <amount> -> Take money from a player
/eco set <player> <amount>         -> Set a player's balance
/eco reset <player>                -> Reset a player's balance to 0
/eco top [page]                    -> Top richest players
```

</details>

---

## 🔐 Permissions

<details>
<summary>Click to view all Permissions</summary>

### Player Permissions (default: true)
```
vault.balance             -> /balance, /bal, /dinero
vault.pay                 -> /pay menu and direct payments
vault.loan                -> /loan, /prestamo and loan features
vault.eco.top             -> /eco top and /vault top
vault.top                 -> /vaultop (top players command)
vault.withdraw            -> /vault withdraw (physical banknotes)
vault.redeem              -> Right-click physical notes to redeem
vault.history             -> /vault history (transaction GUI)
```

### Pay Limits Bypass (default: op)
```
vault.pay.bypass_min      -> Bypass minimum amount limit
vault.pay.bypass_max      -> Bypass maximum amount limit
vault.pay.bypass_limits   -> Alias to bypass min/max limits
```

### Admin Permissions (default: op)
```
vault.eco                 -> Full access to /eco command
  └─ vault.eco.give       -> /eco give | add
  └─ vault.eco.take       -> /eco take | remove
  └─ vault.eco.set        -> /eco set
  └─ vault.eco.reset      -> /eco reset
  └─ vault.eco.top        -> /eco top (also default: true)

vault.admin               -> /vault admin command (reload, update, resetbalances, offlinepay)
vault.offlinepay.view     -> /vault offlinepay list
vault.offlinepay.refund   -> /vault offlinepay refund <id>
```

</details>

---

## 🎯 Placeholders

<details>
<summary>Click to view all Placeholders</summary>

| Placeholder | Description |
|---|---|
| `%vault_balance%` | Current player's raw balance. |
| `%vault_balance_formatted%` | Formatted balance. |
| `%vault_eco_balance%` / `_fixed%` / `_commas%` / `_short%` / `_formatted%` | Economy balance variants. |
| `%vault_currency_symbol%` | Currency symbol from config. |
| `%vault_balance_<player>%` | Raw balance of the specified player. |
| `%vault_balance_formatted_<player>%` | Formatted balance of the specified player. |
| `%vault_ecobalance<0-8>dp%` | Custom decimal places. |
| `%vault_wallet%` / `%vault_bank%` / `%vault_net%` / `%vault_interest%` / `%vault_loan_*%` | Bank / net / loan (see wiki). |
| `%vault_top%` / `%vault_top_<n>%` / `%vault_top_name_<n>%` / `%vault_top_amount_<n>%` | Leaderboard placeholders. |

Same identifiers are also registered under `%vault2_*%`. On secondary servers running Vault2Slave, bank/loan placeholders that are not synced resolve to `0`.

</details>

---

## 🐛 Bug Reports

Please report bugs via **GitHub Issues** on this repository:  
[https://github.com/dpembo/GlobeworksVault2.0/issues](https://github.com/dpembo/GlobeworksVault2.0/issues)

For secondary-server / RPC issues, also see [GlobeworksVault2.0_Slave](https://github.com/dpembo/GlobeworksVault2.0_Slave).

---

## Credits

- Original Vault2.0 by [shalom25](https://github.com/shalom25/Vault2.0) and contributors  
- Globeworks fork & multi-server work: [Globeworks](https://globeworks.uk) / [dpembo](https://github.com/dpembo)

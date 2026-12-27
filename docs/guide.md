# Discord2FA server guide

[Quick start](../README.md#quick-start) · [Upgrading](#migrating-from-v3) · [Commands](#commands-and-permissions) · [Recovery](#recovery-and-outages) · [Settings](#configuration-reference) · [Integrations](#authme)

## Migrating from v3

1. Stop the server and back up the v3 JAR, the entire `plugins/Discord2FA/` directory and any MySQL database. Rehearse the upgrade on a private copy with a separate bot and database. Keep console access during testing.
2. Replace the old JAR. Keep the same storage backend and UUID configuration. If v3 used MySQL, leave `mysql.enabled` on so v4 can find the old tables. Review any console commands that use `%player%` before opening the server.
3. Start the server. Check the import summary, run `/discord2fa setup` and compare `/discord2fa list` with your previous links. Resolve outstanding names and re-add Floodgate players whose old names lacked the prefix.
4. Verify a staff login, a denied login and a backup code before reopening. Ask players to replace their v3 backup codes. To roll back, stop the server and restore the matching JAR, plugin directory and database together.

### What happens to the data?

| v3 data | First v4 start |
| --- | --- |
| `config.yml` | Keeps existing text, comments and the legacy `code-lenght` spelling. Missing keys are appended. If both spellings exist, `code-length` wins. |
| `database.yml` | Imports name-based links into UUID records in `data.yml` and renames the old file to `database-v3-imported.yml` after import. Protect the original file as sensitive data. |
| MySQL `2fa` and `2fa_backup` | Reads the old tables and leaves them in place. |
| Unresolved names | Stores the name and Discord ID in `database-v3-pending.yml` and retries at startup. Review these before allowing players in. Pending entries carry no backup codes. |
| Trusted addresses | Players verify again. v4 discards the old IP data. |
| Backup codes | Resolved accounts retain their codes as salted hashes. Generate a fresh set with `/discord2fa backup`. |

The old `loginsecurity-support` setting has no effect. On a server using LoginSecurity, the Discord check starts at join. The `cancel: false` flags under `canceled-events` no longer turn restrictions off. Explicit whitelists still apply. If you tried an early v4 build with `bot.token` and separate language files, save a copy and transfer your settings into the [current configuration](../src/main/resources/config.yml) manually.

## Linking accounts

**By ID or name.** Run `/discord2fa add <player> <Discord ID>` for a known account. With a name, the bot searches shared servers by username or nickname prefix. Use at least two characters. One exact username match links immediately after a successful test DM. Otherwise choose from up to eight results within 60 seconds. Check the username and server before selecting. Console users can enter the listed ID. Use `@code` to search for a user named “code”.

**By invitation.** In game, run `/discord2fa add <player> code`. Send the eight-character code privately to the intended approver. Whoever redeems it with `/link code:<code>` in Discord controls approval for that player. It works once, survives restarts as a hash and expires in 24 hours by default. `/discord2fa list` shows pending invitations. `/discord2fa remove <player>` cancels one.

**By player request.** With self-service enabled, a player runs `/discord2fa enable` and redeems the code in a DM with the bot or a shared Discord server. If the test DM fails, check the shared server and DM settings, then retry before expiry. Self-service relies on whoever first controls the Minecraft account. Enrol staff yourself and give them `discord2fa.required`.

**Wrong account?** The recipient of an admin link can press **This isn't me** within seven days to remove that link and disconnect a waiting login. **Deny** on a login request rejects that session and clears IP trust while keeping the link. When an admin changes the linked account, a pending check starts over for the new approver.

## Commands and permissions

`/dc2fa`, `/dca` and `/d2fa` are aliases of `/discord2fa`. Run `/discord2fa help [page]` for commands available to you. The long v3 names still work.

| Player command | Purpose |
| --- | --- |
| `/auth <code>` or `/dcauth <code>` | Enter a login or backup code while waiting. |
| `/discord2fa enable` (`link`) | Request a self-service link code if eligible. |
| `/discord2fa disable` (`unlink`) | Request removal when self-service is enabled. Discord confirmation may be required. |
| `/discord2fa status` | Check your link, trusted IP and remaining backup codes. |
| `/discord2fa backup [confirm]` (`generateBackupCodes`) | Generate five single-use codes. Use `confirm` when prompted to replace unused codes. |

| Admin command | Purpose |
| --- | --- |
| `/discord2fa setup` | Check the bot, invite link, member search, storage, integrations and proxy detection. Run in game to test DMs. |
| `/discord2fa add <player> <ID or name>` (`addToVerifyList`) | Verify DM delivery and link a Discord account. |
| `/discord2fa add <player> code` | Issue a private invitation in game. |
| `/discord2fa remove <player> [Discord ID]` (`removeFromVerifyList`) | Cancel a pending code or unlink the player. Supply the ID to remove only a matching link. |
| `/discord2fa list [page]` (`verifyList`) | List links and pending codes, ten entries per page. |
| `/discord2fa info <player>` | Inspect one player. |
| `/discord2fa untrust <player>` | Clear the trusted IP for the next login. |
| `/discord2fa backup <player>` (`generateBackupCodes <player>`) | Replace a player's backup codes in game. |
| `/discord2fa release <player>` (`removeFromCheck`) | Let a waiting player in for this connection. |
| `/discord2fa reload` (`reloadConfig`) | Reload settings and messages. |

`add`, `remove`, `info`, `untrust` and `backup <player>` also work for offline players. For a first join, the server needs a resolvable UUID. Standalone offline-mode servers derive it from the exact case of the Minecraft name.

| Permission | Default | Effect |
| --- | --- | --- |
| `discord2fa.admin` | op | Grants admin commands. |
| `discord2fa.required` | false | Holds unlinked players until an admin adds them. Blocks self-enrolment. |
| `discord2fa.alwaysask` | false | Skips IP trust for linked players. Combine with `required` for staff. |
| `discord2fa.bypass` | false | Overrides both staff permissions. Negate it explicitly for groups with wildcard permissions. |

A player waiting for Discord can run `/auth` and permitted commands from the whitelist. Admin subcommands stay blocked even for operators. Keep the whitelist short.

## Recovery and outages

- **No DM.** Check `/discord2fa setup`, the shared server and the player's DM settings. An optional `fallback-channel-id` posts buttons in a channel when a login DM fails. Only the intended account can act on them. Codes stay private. Limit channel visibility and grant the bot **View Channel** and **Send Messages** there.
- **Discord unavailable.** The default `DENY` policy keeps the check active. A player can still enter a saved backup code. After verifying their identity independently, an admin may use `release` for that connection. Changing the policy to `ALLOW` skips the check during an outage.
- **Storage unavailable.** The default policy refuses login when records cannot be loaded. Check the data directory, MySQL credentials and connectivity. Backup codes depend on readable records. `ALLOW` risks treating protected players as unlinked.
- **Lost codes.** Use `/discord2fa backup` after a verified login. A trusted-IP login or an admin release requires another Discord confirmation. Replacing codes invalidates the old set. Store them separately from Discord.
- **Unexpected login.** Press **Deny** and tell an admin. Check the Minecraft account and Discord sessions. A compromised device with both sessions can approve requests. Shared public IPs can also qualify for trust. Use `alwaysask` for sensitive roles.

## Configuration reference

Edit `plugins/Discord2FA/config.yml`. The [bundled file](../src/main/resources/config.yml) includes the full message catalogue and comments. `/discord2fa reload` applies most settings and reports changes that need a restart. Restart after changing the bot token, activity, pacing, proxy, slash command descriptions, storage, AuthMe hook, metrics or link lifetimes, and when enabling DiscordSRV links.

### Login policy

| Key | Default | Meaning |
|---|---|---|
| `verification-mode` | `BOTH` | Choose buttons (`BUTTON`), a typed code (`CODE`) or both (`BOTH`). |
| `auth-countdown` | `60` | Seconds to verify before disconnect (10–600). |
| `code-length` | `6` | Characters per login code (4–10). Also reads v3's `code-lenght`. |
| `code-type` | `NUMERIC` | `NUMERIC`, `ALPHANUMERIC` or `ALPHABETIC`. `/auth` ignores case. |
| `generate-new-code-always` | `true` | When disabled, a code can carry over to the next login within the attempt window. |
| `number-of-rights` | `5` | Wrong codes allowed before a kick (1–20). Once exhausted, only approval or a backup code works until the window resets. |
| `attempt-window-minutes` | `30` | Minutes to remember failed attempts across logins. |
| `auto-verification` | `true` | Skip verification from a recently verified public IP unless `discord2fa.alwaysask` applies. |
| `auto-verification-hours` | `24` | Hours before IP trust expires. |
| `authentication-for-players.enabled` | `false` | Allow eligible players to enable and disable 2FA. |
| `link-code-expiry-minutes` | `5` | Lifetime in minutes of a self-service code. |
| `admin-link-code-expiry-hours` | `24` | Lifetime in hours of an admin invitation (1–168). |
| `on-bot-unavailable` | `DENY` | When the bot is offline, `DENY` requires a backup code and `ALLOW` skips verification. |
| `on-storage-failure` | `DENY` | When storage fails, `DENY` refuses login and `ALLOW` treats the player as unlinked. |
| `canceled-events.*.whitelisted-*` | `[auth]` for commands, `[PHYSICAL]` for interact, else `[]` | Exceptions for commands, chat, items, blocks, actions and inventory types. |

### Discord and logging

| Key | Default | Meaning |
|---|---|---|
| `server-name` | `My Minecraft Server` | Server name shown in the DM. |
| `bot-token` | `Your token here.` | Bot credential. The default leaves the bot offline. |
| `bot-activity.enabled` / `type` / `value` | `false` / `DEFAULT` / `Minecraft` | Bot presence. `DEFAULT` means playing. Also accepts `LISTENING`, `WATCHING`, `COMPETING`, `STREAMING` and `CUSTOM_STATUS`. |
| `fallback-channel-id` | `''` | Channel for approval buttons if a login DM fails. Empty disables fallback. |
| `logs.enabled` / `logs.admin-ids` | `true` / `[]` | Discord IDs that receive verification reports by DM. The v3 example ID is ignored in this list. |
| `logs-dm-recipients` | `[]` | Additional verified Discord user IDs for admin DMs. The v3 example account must be listed here explicitly. Both lists respect `logs.enabled` and duplicate IDs receive one copy. |
| `logs-channel-id` | `''` | Channel for the same reports. |
| `log-events.*` | `true` | Toggles for `verified`, `wrong-code`, `attempts-exhausted` and `denied`. |
| `bot-dm-pacing.interval-millis` / `max-in-flight` | `250` / `3` | Spacing between DM requests (100–5000 ms) and concurrency (1–10). |
| `bot-proxy.type` / `host` / `port` / `username` / `password` | `NONE` / `''` / `1080` / `''` / `''` | Outbound transport for the bot. Choose `NONE`, `HTTP` or `SOCKS5`. |

### Server and integrations

| Key | Default | Meaning |
|---|---|---|
| `mysql.enabled` / `host` / `port` / `database` / `username` / `password` / `use-ssl` | `false` / localhost / 3306 / minecraft / root / 1234 / false | Enable MySQL in place of `data.yml`. An invalid `enabled` value prevents storage startup and blocks login. |
| `mysql-pool-size` | `4` | Database connections (1–20). |
| `storage-load-timeout-seconds` | `5` | Seconds to wait for player data at login (1–30). |
| `authme-support` | `true` | Wait for AuthMe authentication. |
| `discordsrv-links` | `false` | Use DiscordSRV links when no direct link exists. |
| `bedrock-policy` | `STAFF_ONLY` | See [Bedrock](#bedrock) for `EXEMPT`, `REQUIRE` and `STAFF_ONLY`. Invalid values fall back to `REQUIRE`. |
| `proxy-acknowledged` | `false` | Shorten the startup warning after securing all backends. |
| `check-for-updates` | `true` | Check SpigotMC on startup and announce available updates. |
| `metrics` | `true` | Send bStats metrics for plugin 8019. |

For MySQL, create a dedicated database account and replace the example credentials. Use TLS for remote connections. The JDBC driver comes from the server. If Connector/J reports “Public Key Retrieval is not allowed”, check the TLS configuration and driver version.

### Console actions

| Key | Default | When it runs |
| --- | --- | --- |
| `rights-reached-console-command` | `''` | The player exhausts the wrong-code allowance. A timeout alone costs no attempt. Accepts a string or list. |
| `denied-console-commands` | `[]` | The linked Discord account presses **Deny**. Accepts a list. |

Review inherited v3 actions before starting v4. `%player%` identifies the **account owner**, who may be the person reporting an unwanted login. `%ip%` identifies the connecting address. Commands containing `%ip%` are skipped for non-public addresses. A public IP may be shared by several players.

### Messages

| Key | Default | Meaning |
|---|---|---|
| `hold-style` | `SIT` | `SIT` seats waiting players on an invisible armour stand. `FREEZE` holds them without an entity. |
| `chat-spacing` | `true` | Separate consecutive message blocks with a blank line. |
| `reminder-style` | `COMPACT` | Use short reminders (`COMPACT`) or repeat the full prompt (`V3`). |
| `reminder-interval-seconds` | `20` | Seconds between chat reminders (5–120). |
| `titles` / `sounds` | `true` / `true` | Show verification titles and play success or error sounds. |

With `SIT`, a held player on Paper 1.8.8 can look around without walking away. Movement updates keep the same seat after spawning. An admin teleport moves the seat to the new location.

On upgrade, the plugin recognises earlier stock login, title, status and help messages and uses the new wording in memory. It leaves the text in your file intact. Custom wording and explicitly disabled messages are preserved. Backup logins use `messages.auth-command.backup-code-used` as their single confirmation. Code and button logins use `messages.auth-command.auth-success-message`.

Edit `messages.*` and `logs.player-*` for v3 texts, and `v4-messages.*` for new prompts, titles, formatting and buttons. The plugin understands colour codes, `%nl%` for line breaks and placeholders such as `%player%`, `%code%`, `%countdown%` and `%rights%`. Set a message to `''` to suppress it. A key with no value uses the default.

`messages.auth-message.format-1` controls the first prompt. `format-2` controls the repeated v3 reminder. With `COMPACT`, players see the full prompt once and shorter reminders afterwards. Paper 1.8.8 uses chat for the countdown. Newer versions also have an action bar. Clients without clickable chat receive instructions in plain text.

## AuthMe

Leave `authme-support: true` when using AuthMe. Linked and required players are held while AuthMe handles registration, login, session restore or its own second factor. AuthMe's `loginTimeout` runs first. Two ticks after successful login, Discord2FA starts its own countdown if verification is needed.

During the first step, the plugin allows AuthMe's login commands, including email recovery and TOTP verification. Changing the account's email or adding and removing TOTP is blocked during the hold. During the Discord step, use `/auth`. When AuthMe is installed with the hook disabled, the plugin warns and permits login commands during the hold, but the timers may overlap.

## DiscordSRV

Use a dedicated Discord2FA bot to isolate DMs, commands and rate limits. To reuse DiscordSRV account links, install DiscordSRV 1.27 or newer, set `discordsrv-links: true` and restart. A direct Discord2FA link takes priority. The plugin checks DiscordSRV at login for players without a direct link.

> [!WARNING]
> Only reuse links if you trust how DiscordSRV established them. On offline-mode servers, use direct Discord2FA links. A name-based link can be established before password verification.

If DiscordSRV is unavailable, a previously known DiscordSRV link blocks login. A player with no known link may enter without a Discord check unless another policy requires it. The plugin logs that case and blocks self-linking for the session. Check `/discord2fa setup` before relying on this integration for staff.

A first “unlinked” result clears IP trust. A second such login clears the remembered link and its backup codes. A changed Discord account also clears trust and backup codes.

## Bedrock

With Floodgate, `STAFF_ONLY` checks linked players and applies the staff rules to unlinked players with `required` or `alwaysask`. `REQUIRE` uses the Java policy. `EXEMPT` skips the Bedrock check. With Floodgate only on the proxy, recognition depends on Floodgate's UUID format. Players without clickable chat can type the commands shown.

## Behind BungeeCord or Velocity

1. Install Discord2FA on **every backend** and share the MySQL database. There is no proxy-side plugin.
2. Limit backend connections to the proxy with private bindings or firewall rules. Configure BungeeCord IP forwarding or Velocity modern forwarding.
3. Check `/discord2fa setup` on each backend. If AuthMe uses `Hooks.sendPlayerTo`, the transfer can happen before Discord approval. Protect the destination or disable automatic transfer.
4. Set `proxy-acknowledged: true` after checking each backend. This shortens the startup warning.

### Outbound bot proxy

`bot-proxy` routes the bot's REST and gateway connections. The proxy must reach `discord.com` and `gateway.discord.gg` over port 443. The Minecraft server still resolves the proxy's own hostname. Restart after editing these settings.

```yaml
bot-proxy:
  type: SOCKS5
  host: 203.0.113.10
  port: 1080
  username: ''
  password: ''
```

Replace the example address with your proxy's address. HTTP proxies must support `CONNECT`. This setting affects the bot only. Players still need their own access to Discord or saved backup codes.

## Verifying a build

Run `mvn -B -ntp clean package` with JDK 17 and Maven 3.9. A first build needs network access to fetch dependencies, including the server APIs. The tests use simulated Discord responses and temporary storage. To include the optional real Log4j check on macOS or Linux, supply matching API and core JARs from a test server.

```sh
mvn -B -ntp -Dd2fa.log4j.jars=/path/to/log4j-api.jar:/path/to/log4j-core.jar clean package
```

### Two-player Paper check

Run this from the repository root after packaging the plugin. You need Python 3.9+, Node.js 22+, npm, the Java runtime for your Paper version and an initialized **test** directory for that same Paper build. Supply your own Paper JAR and a directory where you have accepted the Minecraft EULA. No Minecraft account, launcher or Discord credentials are needed.

```sh
npm ci --prefix tools/paper --ignore-scripts
python3 tools/check-paper.py 1.21.11 /path/to/paper.jar /path/to/paper-test-directory
```

Use `--java /path/to/java` to select a different server JVM, or `--plugin /path/to/build.jar` to compare builds. The [runner](../tools/check-paper.py) copies only `eula.txt` and the runtime caches (`cache`, `libraries` and `versions`) to a temporary directory. It starts a fresh world on a loopback port, loads the packaged defaults and a synthetic YAML record, then shuts the server down and removes the temporary directory.

Two [Mineflayer clients](../tools/paper/players.cjs) join the server. One tries to walk, chat and run a command before verification. The second measures movement and checks which messages were visible. The test also checks that walking keeps the same seat, a wrong code costs one attempt, a backup code restores walking, chat and commands and the spent code fails after reconnecting. A failed check exits with a non-zero status.

Mineflayer 4.39 sometimes pauses physics after the server removes a seat. Once the client has seen the seat disappear and verified chat works, the runner can request a same-position teleport to resume physics. The observer then checks that the player walks more than two blocks from that position.

This checks server behaviour with automated clients. It does not render the vanilla UI or contact Discord. Paper 26.3 is outside the pinned client's tested versions.

### MySQL integration tests

Run [the MySQL check](../tools/check-mysql.py) separately with Python 3.9+, Maven, a JDK, `mysqld` on your PATH and a local Connector/J JAR. Use an unprivileged account on macOS or Linux.

```sh
python3 tools/check-mysql.py /path/to/mysql-connector-j.jar
```

The runner starts a temporary MySQL instance on loopback with its own data directory and a generated test account requiring TLS. It creates four test databases and removes the instance afterwards. [The tests](../src/test/java/io/github/eylexlive/discord2fa/storage/SqlStorageMySqlIT.java) check v3 migration, early v4 schema upgrades and invitation persistence, one-time consumption of a backup code across two connection pools, and rollback after a failed write.

We ran these tests with MySQL 26.10.0 and Connector/J 8.2.0 and 9.2.0. We also started Paper 1.21.11 twice against MySQL with its bundled 9.2.0 driver and checked that the imported link and backup codes survived the restart.

### Live deployment checklist

The Paper runs in the [compatibility table](../README.md#compatibility-and-testing) are separate from Maven. Use a private test server and a non-staff test account to check your deployment.

1. Link the account, grant `discord2fa.alwaysask` and ensure `discord2fa.bypass` is absent. Reconnect. Verify that moving and chatting stay blocked until approval.
2. Approve the login, save backup codes, then reconnect and press **Deny**. Confirm that the waiting connection ends and the account stays linked.
3. Reconnect and wait out `auth-countdown`. Check the disconnect message. On the next login, try one saved backup code and check the remaining count with `/discord2fa status`.
4. Use a separate test account for an admin invitation. Redeem the code once with `/link`. Confirm that a second redemption fails. For a direct admin link, check that **This isn't me** removes the link and ends any waiting login.
5. Check the console and log files for errors. Confirm that command logs mask `/auth` arguments before sharing any output.

The current snapshot still needs a live Discord run. Test your own database settings, proxy network and Bedrock clients where applicable.

## Privacy

Protect `config.yml`, `data.yml`, database exports and previous backups. Player records use UUIDs and Discord IDs. Trusted addresses and new backup codes are hashed with a server salt stored in `meta.salt` or `d2fa_meta`. Losing the salt breaks existing salted backup codes. Keep it with the data when restoring.

The plugin masks `/auth` and `/dcauth` arguments in standard server command logs. If filter installation fails, review the warning and consider `commands.log: false` in `spigot.yml`. Command-spy plugins and third-party logs can still expose secrets. Restrict access to notification channels, logs and backups.

With `metrics: true`, bStats receives standard metrics plus storage type, verification mode, hold style, language and integrations. `check-for-updates: true` makes a startup request to SpigotMC. Disable these settings individually and restart to opt out.

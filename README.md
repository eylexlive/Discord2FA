# Discord2FA

**Approve Minecraft logins from Discord.** When a linked player joins your Spigot or Paper server, Discord2FA holds them in place and sends a private login request. They can approve it in Discord, enter a code in Minecraft, or deny a login they don't recognize.

[Quick start](#quick-start) · [Upgrade from v3](docs/guide.md#migrating-from-v3) · [Commands](docs/guide.md#commands-and-permissions) · [Configuration](docs/guide.md#configuration-reference) · [Server guide](docs/guide.md)

> [!IMPORTANT]
> **4.0.0-rc.1** is a release candidate for private testing. [Read the release notes](CHANGELOG.md) and rehearse the upgrade on a copy of your server. The [SpigotMC listing](https://www.spigotmc.org/resources/discord2fa.75451/) covers earlier releases.

## What players see

| In Minecraft | In Discord |
| --- | --- |
| Join the server and log in through AuthMe if installed. | Check the server name, masked IP address and time in the bot's DM. |
| Movement, chat and most commands stay blocked during the check. | Press **Approve** to play. Press **Deny** to disconnect an unexpected login. |
| Prefer typing? Run `/auth <code>` before the countdown ends. | The same DM includes a code in the default `BOTH` mode. |
| If the bot is offline, enter a saved backup code with `/auth`. | Each backup code works once. Generate a fresh set in game with `/discord2fa backup`. |

By default, a verified public IP can stay trusted for 24 hours. Grant `discord2fa.alwaysask` to require a check on every login for linked players.

<details>
<summary>View the backup login screen on Paper 26.3</summary>

![Orange Discord 2FA title and backup code prompt with the bot offline on Paper 26.3](docs/preview/backup-login-26.3.png)

</details>

## Quick start

1. **Build the plugin** with JDK 17 and Maven 3.9. Run `mvn -B -ntp clean verify` from the repository root.
2. **Install** `target/Discord2FA-4.0.0-rc.1.jar` in `plugins/` while the server is stopped. Leave the `original-` JAR in `target/`. Start the server once to generate the configuration, then stop it.
3. **Create a bot** in the [Discord Developer Portal](https://discord.com/developers/applications). Leave privileged gateway intents off. Set `bot-token` and `server-name` in [`plugins/Discord2FA/config.yml`](src/main/resources/config.yml). Keep the token private.
4. **Restart** and run `/discord2fa setup` as an admin. Open the invite link and add the bot to a Discord server your players share. The default DM flow needs no server permissions.
5. **Link a test account** with `/discord2fa add <player> <Discord ID>`. Check the bot's DM, reconnect and approve the login. Then run `/discord2fa backup` and store the five codes somewhere safe.

### Protect staff accounts

Verify each person's Discord ID and link their account **before** enabling the staff policy. Grant `discord2fa.required` and `discord2fa.alwaysask`. Explicitly deny `discord2fa.bypass` if your permission system grants wildcards. A required player without a link must wait for an admin to add them.

If you use [DiscordSRV](docs/guide.md#discordsrv), a first-time player may have no locally recorded link during an outage. Enrol staff directly and test the required-account policy before opening the server.

### Let players opt in

Set `authentication-for-players.enabled` to `true`. Players run `/discord2fa enable` in Minecraft, then `/link code:<code>` in Discord. The code expires after five minutes by default. For private invitations, an admin in game can issue a [single-use link code](docs/guide.md#linking-accounts) even with self-service off.

## Migrating from v3

**No backup copy of `config.yml` is created automatically.** Stop the server and save the plugin folder, JAR and database before upgrading. Keep the same storage backend. Check `database-v3-pending.yml` for unresolved players before reopening. Follow the [migration and rollback guide](docs/guide.md#migrating-from-v3) for the import details.

- The first login needs fresh verification. IP trust now expires after `auto-verification-hours` (24 by default). With `on-bot-unavailable` set to `DENY`, keep backup codes ready.
- Review `rights-reached-console-command` before enabling penalties. The old `canceled-events.*.cancel: false` switches no longer disable restrictions. The legacy `code-lenght` spelling still works.
- With `authentication-for-players.enabled` on, players use `/link` in Discord to complete enrolment. The LoginSecurity hook has been removed.
- Existing scripts can keep using `/dca` and the v3 commands `addToVerifyList`, `removeFromVerifyList`, `verifyList`, `removeFromCheck`, `generateBackupCodes` and `reloadConfig`.

### Behind BungeeCord or Velocity

AuthMe's `Hooks.sendPlayerTo` can transfer players before verification finishes. Install Discord2FA on every backend, restrict direct connections and [check forwarding](docs/guide.md#behind-bungeecord-or-velocity).

### Before reopening

Follow the [live deployment checklist](docs/guide.md#live-deployment-checklist). Test a staff login, a denial, a backup code, invitations and removal of an incorrect link.

## Compatibility and testing

The plugin targets Java 8 bytecode. Use the Java version required by your Minecraft server. Folia is unsupported.

| Paper versions | Java used locally | Local checks |
| --- | --- | --- |
| 1.8.8, 1.12.2, 1.16.5 | 8 | Server startup and automated player sessions |
| 1.20.4, 1.21.11 | 21 | Server startup and automated player sessions |
| 26.3 | 25 | Server startup and a separate Minecraft client session with the bot offline |

[Run a two-player Paper check](docs/guide.md#two-player-paper-check) with a temporary world and an offline bot. A second player observes movement and chat while the first completes verification and tries to reuse a spent backup code. The [MySQL integration tests](docs/guide.md#mysql-integration-tests) run separately on a disposable database.

On Paper 26.3, the Minecraft client displayed the login title and countdown. We checked the wrong-code response, signed in with a backup code and checked the status and help menus. The server log masked both attempts as `/auth ***`.

On Paper 1.21.11 with AuthMe 6.0.1, we checked both registration and returning-player login. [Simulated Discord tests](src/test/java/io/github/eylexlive/discord2fa/auth/EndToEndTest.java) cover account changes, notification routing and the seven-day link rejection window after a YAML restart. Live Discord verification is pending for this candidate.

The [Maven build](docs/guide.md#verifying-a-build) runs the tests, checks API compatibility across the six versions and inspects the packaged JAR. It downloads dependencies on the first run. No bot token is needed.

- [AuthMe login order](docs/guide.md#authme) · [DiscordSRV links](docs/guide.md#discordsrv) · [Floodgate and Bedrock](docs/guide.md#bedrock)
- [BungeeCord and Velocity](docs/guide.md#behind-bungeecord-or-velocity) · [Recovery and outages](docs/guide.md#recovery-and-outages) · [Privacy](docs/guide.md#privacy)

## Project history

Discord2FA first appeared on [SpigotMC](https://www.spigotmc.org/resources/discord2fa.75451/) in 2020 and has recorded over **12,000 downloads** there. The [bStats history](https://bstats.org/plugin/bukkit/Discord2FA/8019) below shows how many servers reported the plugin over time. It includes earlier versions.

![Monthly median of servers reporting to bStats, from February 2020 through December 2026. The median reached 99 in February 2021 and was 6 in December 2026 through the 26th.](docs/servers.svg)

[Monthly data](docs/servers.csv) · Each point is the median of available bStats samples for that UTC month. The series starts on 21 February 2020 and ends on 26 December 2026. Servers with metrics disabled are absent.

## Contributing

For a [bug report](https://github.com/eylexlive/Discord2FA/issues), include your server build, Java version, relevant plugins and steps to reproduce. Remove tokens, addresses, Discord IDs and codes from logs. For a change, add a regression test and run `mvn -B -ntp clean verify`.

[GNU General Public License v3](LICENSE)

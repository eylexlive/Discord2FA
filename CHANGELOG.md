# Discord2FA release notes

## 4.0.0-rc.1

This candidate is for a private test server. Keep your production installation and a matching backup until you have completed the [live Discord checks](docs/guide.md#live-deployment-checklist).

### Changes since v3

- Players can approve or deny a login in a Discord DM. In the default mode they can also type `/auth <code>`. A saved backup code works once, including during a bot outage.
- The orange login prompt shows the remaining time. Verification clears the countdown and releases the player. Paper 1.8.8 shows the timer in chat.
- An admin can link a player directly or issue a private invitation. The Discord recipient of a direct link can reject it for seven days. Rejecting a login keeps the link and clears IP trust.
- Trusted public addresses expire after 24 hours by default. Use `discord2fa.alwaysask` for accounts that should verify on every login.
- The plugin supports UUID-based YAML and MySQL storage, AuthMe login ordering, optional DiscordSRV links and Floodgate policies. LoginSecurity support has been removed. Folia is unsupported.

### Upgrade and recovery

1. Stop all servers using the same database. Save the old JAR, plugin folder and database together. The upgrade edits the configuration in place. Keep the same storage backend and player UUID settings.
2. Rehearse on a private copy. If both v3 YAML and SQL data exist, check for stale entries before import. YAML takes priority for the same UUID. Review `database-v3-pending.yml` for unresolved names. These entries alone do not protect accounts.
3. Compare the link list with your backup. Verify a staff login on each backend and issue fresh backup codes. Earlier trusted addresses do not carry over.
4. For rollback, restore the JAR, plugin folder and database from the same backup. Review code use and account changes made after the backup.

See the [migration guide](docs/guide.md#migrating-from-v3) for failed imports, pending names and proxy deployments.

### Changes since the v4 snapshot

- The importer preserves unresolved names across retries and stops on malformed or unwritable retry data. MySQL tracks completed imports to prevent old links from reappearing after the last v4 record is deleted.
- Discord errors omit raw response and listener text. Rejected requests finish without leaving pending operations. Resolving a fallback channel request waits for its message edit.
- The update check orders numbered candidates correctly between snapshots and the stable release.

### Testing limits

The [test matrix](README.md#compatibility-and-testing) distinguishes actual player sessions from startup checks. The two-player runner covers five Paper versions. On Paper 26.3 we checked startup and used a separate Minecraft client to test backup login with the bot offline. The automated tests simulate Discord responses. A real bot and test accounts are still needed to check delivery, interactions and channel permissions.

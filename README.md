![Discord2FA](https://user-images.githubusercontent.com/38813828/103137283-96187e80-46d8-11eb-97e5-16f206cbcbab.png)

# Discord2FA 4

Discord2FA adds a second login step to a Minecraft server. When a protected player joins, the server holds them in
place and the plugin's Discord bot sends them a direct message. The player presses **Approve** in Discord (or types a
code with `/auth`); only then can they move, chat, run commands or touch anything. **Deny** kicks that login, clears
the account's trusted IP and, if `logs.admin-ids` or `logs-channel-id` is set, tells the server's admins.

**Coming from Discord2FA 3.5?** Drop the new jar in. Your `config.yml` is read as it is: same keys, your own
messages, same commands (`/discord2fa addToVerifyList`, `verifyList`, ...). The new settings are added at the end of
the file; nothing else in it is changed. See "Migrating from v3". (This v3 compatibility is covered by unit tests,
including the YAML parser of every supported server version, but has not been run on a real server yet.)

**For AuthMe servers it is the missing second step.** AuthMe checks the password; Discord2FA then checks that the
person typing it also controls the player's Discord account. It adds what AuthMe itself does not offer: 2FA forced
on staff by permission, recovery (backup) codes, and Discord approval. (AuthMe closed those requests as "not
planned" in April 2026; its only second factor is built-in TOTP.)

* [SpigotMC page](https://www.spigotmc.org/resources/discord2fa.75451/)
* [bStats](https://bstats.org/plugin/bukkit/Discord2FA/8019)

> **Status of this branch (4.0.0-SNAPSHOT).** It builds and every unit test passes. A build from before the
> hardening phase was loaded on real Paper servers (1.8.8 to 26.3) and run end to end with a real bot and client on
> Paper 26.3. The hardening features (everything marked *new* below) have been tested only by unit tests so far. See
> "What has been tested" at the end.

## New in this build (to be completed)

> **Placeholder for the Amendment A5 release notes.** The items come from the implementation notes
> (`docs/v4-notes/A5.md`, `docs/v4-notes/A5-B.md`). Check each one against the finished build before release, then
> remove this note.

- **Enrolment by Discord name (A7).** `/discord2fa add <player> <Discord name>` searches every Discord
  server the bot is in (by the start of the username or server nickname, at least 2 letters, a leading `@` is
  ignored). When exactly one member's **username** is what you typed, the player is linked at once (as with an ID);
  otherwise you get a list of at most 8 members (`@username` first, then the display name, the server, and tags:
  *name only* when only a nickname or display name matched, *new* when the member joined less than 7 days ago) with
  a `[Select]` button each; the list works for 60 seconds. On the console the list shows the IDs to type.
  `add <player>` alone tells you what to type (clickable) and offers `[Link code]`. Searching needs no
  privileged intent (the bot uses Discord's member-search REST call). `/discord2fa setup` shows whether it works.
- **Every admin link is announced (A7).** The Discord account gets a message with the server and player name and a
  `[This isn't me]` button (7 days; pressing it removes the link and tells the admins; a login that is waiting
  for that account at that moment is kicked, not let in). You see the account
  (`@username`), whether it replaced another account (that account is told by DM) and whom else it approves, with
  `[Undo]`. The player is told now, or once at the next join. Other online admins and the `logs` channel get a line.
  Self-links (`/discord2fa enable`) and redeemed link codes are announced to online admins and the `logs` channel too.
  `removeFromVerifyList` tells the player and the old Discord account. `verifyList`, `info` and `status` show
  `@username` where known.
- **Staff are enrolled by an admin (A7).** A player with `discord2fa.required` and no link can no longer link
  themselves (no trust on first use for staff), even with `authentication-for-players.enabled: true`; they are told to
  ask an administrator, and online admins get a line with `[Add]`.
- **Enrolment with a link code.** `/discord2fa add <player> code` (A7: was the bare form) gives the admin a
  one-time link code for that player. *(A7)* Whoever uses the code becomes the player's approver, so give it only to
  that person; codes survive a restart (stored as a hash only). It works in game only, also for players who never joined and while
  self-service (`authentication-for-players.enabled`) is off. The code has 8 characters, can be used once and is
  valid for `admin-link-code-expiry-hours` (default 24). It is shown as `XXXX-XXXX` with the same look-alike-free
  characters as backup codes (self-service codes from `/discord2fa enable` use them too) and is accepted with or
  without the dash, in any case; clients that support it can click the code to copy it. The admin gets a ready
  sentence to pass on. Whoever owns
  the Discord account runs `/link code:<code>` and gets the usual test DM. `verifyList` lists pending codes (not the
  codes themselves), and `removeFromVerifyList <player>` cancels one. The v3 form with an ID works as before. An
  invalid ID gets a hint on how to copy a Discord user ID.
- **Backup codes.** New codes look like `ACDEF-HJKMN`. They use 22 characters with no look-alikes (no `0 O Q`,
  `1 I L`, `5 S`, `6 G`, `8 B` or `2 Z`), which gives about 44.6 bits per code. Older codes keep working. Players
  may type a code with or without the dash, with spaces, in any case. New codes are also sent to the player's
  Discord DMs. Replacing unused codes asks for `generateBackupCodes confirm` first; the confirm counts only within
  60 seconds after that question was shown to the same player. After using a code the player
  is told how many are left. Generation is offered right after linking. A player is told when an admin made new
  codes for them. In chat a code gets click-to-copy only for clients known to be 1.16 or newer (see "Clickable
  chat" below); everyone else gets plain bold text. A code is never put into the chat box.
- **Grouped help.** Players and admins get separate help, one line per command. The lines are clickable:
  argument-less harmless commands run on click, the others are put into the chat box. Every line also reads as
  plain text. In game the help comes in pages that fit the chat window (`/discord2fa help 2`, the last line of a page
  is a clickable "Next/Back"); the console gets everything at once. A help text you customised is kept, followed by
  one line that points to the new commands.
- **`/auth` codes no longer reach the server log.** The server logs every typed command. This build masks the
  argument of `/auth` and `/dcauth`, with or without a prefix such as `/discord2fa:auth` and in any letter case. The
  console and `logs/latest.log` show `Steve issued server command: /auth ***`. See "Security details".
- **DiscordSRV and AuthMe fixes**: see the AuthMe and DiscordSRV sections below.
- **Countdown.** Without an action bar (1.8.8) the chat reminder shows the seconds left. In the last seconds a
  single short line replaces the full reminder.
- **Clearer texts.** No hint to run `enable` when self-service is off. No "we sent a code" after a DM failed. In
  the default mode a hint that the Approve button in Discord also works. `reloadConfig` says what was reloaded and
  what needs a restart. `/auth` from a player with nothing to verify gets its own answer.

**Clickable chat.** Lines are sent through the server's BungeeCord chat API. The server translates them for each
client version: the clicks arrived in each version's own format on 1.8.8, 1.16.5 and 1.21.11 (26.3 not observed,
no headless client; its API has the same methods). The console, and servers without that
API, get the same line as plain text. Bedrock players see the text without the click, because Geyser drops clicks.
A copy click is sent only when two things are true:

1. The server has the copy action. It is present on 1.16.5, 1.20.4 and 1.21.11, and absent on 1.8.8 and 1.12.2.
2. The client is known to be 1.16 or newer. With ViaVersion installed, ViaVersion is asked. Without it, the client
   has the server's version, but only when no proxy (BungeeCord/Velocity) and no ProtocolSupport is detected.
   Otherwise the client may be older and translated.

The second check exists because ViaBackwards turns copy into "put into chat box" for 1.15 and older clients.
Without it, one Enter would post the backup code in public chat.

## What this does and does not stop

**It stops:**

- Someone who knows, guessed or bought a player's password (or, on an offline-mode server, simply joins with their
  name) from playing as that player without also controlling the player's Discord account.
- A staff account being used right after it was stolen: with `discord2fa.required` staff cannot play without a
  linked Discord account, and with `discord2fa.alwaysask` every staff login needs a fresh approval, whatever the IP.
- Riding someone else's approval: an approval belongs to the one connection (address and a random per-join number)
  that was challenged. A second login with the same name is refused while the first one is waiting for Discord,
  and an approval can never let a different connection in.
- A held player using their rights before the check: movement, chat, commands, blocks, inventory, items, damage and
  interaction are frozen from the first tick. Behind AuthMe only AuthMe's own login commands (`/login`, `/register`,
  `/email`, `/captcha`, `/totp`, `/verification`) work before the AuthMe login; after it, until the Discord step is
  done, only `/auth` and the commands in `canceled-events.command-use.whitelisted-commands`; never `/authme`, op
  commands or the `/discord2fa` admin commands.
- Spamming the owner with requests *(new)*: after 5 unanswered Discord requests for one account from one public
  address within 10 minutes, that address is refused for the account until the window passes, and a Deny refuses the
  denied address for 10 minutes. Logins from shared or private addresses are not capped (the owner would be refused
  too).
- Silent failure: if the bot is offline or player data cannot be loaded, protected players are kept out by default
  (they can still use a backup code), and the console says why.

**It does not stop:**

- **A fully compromised staff PC.** Info-stealers such as WeedHack take the Minecraft session and the Discord login
  from the same machine; an attacker with remote control can press Approve too.
- **The first link of a normal player.** Self-linking is trust on first use: whoever logs into a not-yet-linked
  account first can link it to their own Discord (admins are told). *(A7)* Staff with `discord2fa.required` cannot
  link themselves; add them yourself (`/discord2fa add <player> <Discord name>` works before their first
  join).
- **A proxy network where it is not installed everywhere.** Discord2FA protects the server it runs on. Behind
  BungeeCord or Velocity a player can switch to another backend with `/server`, and a backend that can be reached
  directly can be joined with any name. Install it on every backend and close the backends to the internet. The
  plugin detects proxy setups and prints a warning on every start until you confirm (`proxy-acknowledged`).
- **A trusted IP shared with an attacker.** A trusted IP lets logins from that IP skip Discord for its lifetime
  (24 h by default). Households, schools, CGNAT and VPNs share public IPs. Give staff `discord2fa.alwaysask`.
  *(New:)* addresses that are not public (loopback, private ranges, CGNAT `100.64.0.0/10`, IPv6 ULA; typical for a
  tunnel or a proxy without IP forwarding) are never trusted: every login from them is checked on Discord.
- **Approvals pressed carelessly.** The message shows the player name, server, masked IP, time and whether the IP is
  new; it cannot stop a user who approves a login they did not make.
- **A leaked data file.** Hashes are salted, but the salt is stored next to them; backup codes can be brute-forced
  from a leaked `data.yml` / database with enough GPU time. Protect it like a password database.
- **Discord being unreachable** from your server (some networks block it; see `bot-proxy`) or for the player.

## What it does

- **The code and an Approve button** in one Discord DM (default `verification-mode: BOTH`; the DM starts with your
  `messages.discord-message`, "Your auth code: ..."), or only buttons, or only the code typed with `/auth <code>`. The
  message is a classic Discord message, so phone notifications show its text. `code-type` NUMERIC, ALPHANUMERIC or
  ALPHABETIC as in v3.
- **Login details in the DM** *(new)*: a second line with the server name, masked IP, time, and whether the IP is new
  or known (`v4-messages.discord.login-details`; set it to `''` to leave it out).
- **Players enable 2FA themselves** (when `authentication-for-players.enabled: true`): `/discord2fa enable` shows a
  one-time code, the player runs the bot's `/link code:<code>` command in Discord (v3's "type your Name#1234 in the
  chat" no longer works with Discord's new user names). *New:* the bot sends a test DM first and refuses (keeping the
  code) if it cannot reach the player, saying exactly why (no shared Discord server, DMs closed, rate limit, ...).
- **Fallback channel** *(new)*: if a login DM cannot be delivered, the request is posted in a private channel you
  choose, mentioning the player; only that player's Discord account can press the buttons. Codes are never posted
  there.
- **Backup codes** (`/discord2fa generateBackupCodes`): five one-time codes that get a player in when Discord is down. *New:*
  they are shown at once only right after a Discord approval (or code, backup code, own link) in the same
  connection; after a trusted-IP login or an admin release the linked Discord account must confirm first.
- **Trusted IP** (`auto-verification`): after a successful check, logins from the same IP skip the check for
  `auto-verification-hours` (24), bound to the player's UUID, a salted hash of the IP and the expiry. *New:*
  `discord2fa.alwaysask` turns it off per group; Deny, disabling 2FA and `/discord2fa untrust <player>` clear it.
- **Staff must use 2FA**: players with `discord2fa.required` and no link are held until an admin adds them with
  `/discord2fa add` *(A7: they can no longer link themselves)*.
- **Deny = "not me"**: kicks the login, clears the account's trusted IP, notifies admins and *(new)* can run console
  commands (`denied-console-commands`, for example a temporary IP ban).
- **AuthMe 5.6 / 5.7 / 6.x**: the Discord step starts after the AuthMe login; linked or required players are held from
  the first tick until then.
- **Bedrock / Floodgate** *(new)*: `bedrock-policy` EXEMPT, REQUIRE or STAFF_ONLY. Default STAFF_ONLY: a Bedrock
  player with 2FA (a link) is always checked, as in v3; one without 2FA is held to enable it only with
  `discord2fa.required` / `alwaysask` (console players often cannot open Discord on the same device).
- **Proxy detection** *(new)*: BungeeCord (spigot.yml) and Velocity (Paper config) setups are detected and a loud
  warning explains what to secure.
- **`/discord2fa setup`** *(new)*: checks the bot, prints its invite link, tests a DM to you, shows storage, hooks
  and proxy detection, and names the next missing step.
- **Outbound proxy for the bot** *(new)*: HTTP or SOCKS5, for networks where Discord is blocked.
- **DiscordSRV**: optionally, a DiscordSRV account link counts as a Discord2FA link.
- Waiting players sit on an invisible armor stand, as in v3 (`hold-style: SIT`), or just freeze (`FREEZE`).
- Every text is in `config.yml` and editable: the v3 texts under `messages:` (same keys, same look), the texts of the
  new features under `v4-messages:`. English only (v3 had no other language either).

## 60-second setup

1. Open the [Discord developer portal](https://discord.com/developers/applications), create an application, open
   **Bot** and press **Reset Token**. Copy the token. **No privileged gateway intent is needed**: leave all three
   intent switches off.
2. Drop `Discord2FA-4.0.0-SNAPSHOT.jar` into `plugins/` and start the server once. Put the token into
   `plugins/Discord2FA/config.yml`:
   ```yaml
   bot-token: 'your-token-here'
   ```
3. Restart the server. The console says `Discord bot connected as <bot name>.` and prints the bot's invite link.
4. Run `/discord2fa setup` (in game as an admin, or in the console). It prints the bot's invite link (scopes `bot`
   and `applications.commands`, no permissions). Open it and add the bot to your Discord server: players must share
   a server with the bot, otherwise Discord does not let the bot DM them. The console cannot test a DM, so there
   the last line points you to step 5.
5. Add yourself: `/discord2fa add <your name> <your Discord name>` (or your Discord ID). Or set
   `authentication-for-players.enabled: true`, then in game `/discord2fa enable` and in Discord (DM with the bot, or
   any server the bot is in) `/link code:<code>`. Either way the bot sends a test DM first. Run `/discord2fa setup`
   again; it should say "Next step: none". Then `/discord2fa generateBackupCodes` and keep the codes somewhere safe.
6. Give your staff groups `discord2fa.required` and `discord2fa.alwaysask`.

Without a token the plugin still starts, logs one instruction, and treats the bot as offline (linked players are
handled by `on-bot-unavailable`).

## Commands and permissions

*(A7)* The short names are the ones shown everywhere; the long Discord2FA 3 names are also accepted (any upper/lower
case, as in v3), so old habits, scripts and v3 texts keep working.

| Command (also accepted) | Who | What |
|---|---|---|
| `/auth <code>` (`/dcauth`) | held player | enter the Discord code or a backup code |
| `/discord2fa enable` (`link`) | player | show a one-time code to enable 2FA (needs `authentication-for-players.enabled: true`; not for players with `discord2fa.required`, A7) |
| `/discord2fa disable` (`unlink`) | player | disable 2FA (needs `authentication-for-players.enabled: true`; asks for a Discord confirmation unless you just passed a check) |
| `/discord2fa backup` (`generateBackupCodes`) | player with 2FA | five new backup codes (older ones stop working); right after a Discord approval in this connection at once, otherwise after a confirmation in Discord |
| `/discord2fa status` *(new)* | player | your 2FA, trusted IP and backup-code count |
| `/discord2fa add <player> <discord id>` (`addToVerifyList`) | admin | add a player; the Discord user is looked up and sent an informative DM first (with `[This isn't me]`). Works before the player's first join (see below) |
| `/discord2fa add <player> <Discord name>` *(A7)* | admin | search the bot's Discord servers; an exact username links at once, otherwise a pick list with `[Select]` (60 s) |
| `/discord2fa add <player> code` *(A7)* | admin, in game only | a one-time link code for the player (`/link code:<code>` in Discord); type `@code` to search a Discord name "code" |
| `/discord2fa remove <player> [discord id]` (`removeFromVerifyList`) | admin | remove a player (also removes trusted IP and backup codes); with the id *(A7)* only while that account is still the link (`[Undo]` uses this) |
| `/discord2fa list [page]` (`verifyList`) | admin | players with 2FA, `name/@username` (or the id), 10 per page, then pending link codes |
| `/discord2fa backup <player>` (`generateBackupCodes <player>`) | admin, in game only | new backup codes for a player (never shown in the console, which is logged) |
| `/discord2fa release <player>` (`removeFromCheck`) | admin | let a waiting player in without the Discord step |
| `/discord2fa reload` (`reloadConfig`) | admin | reload `config.yml` (settings and texts) |
| `/discord2fa info <player>` *(new)* | admin | one player's data |
| `/discord2fa untrust <player>` *(new)* | admin | clear the player's trusted IP: the next login is checked on Discord |
| `/discord2fa setup` *(new)* | admin | setup check and next step (see above), including whether the Discord member search works |

`/discord2fa` alone (or `/discord2fa help [page]`) shows admins the v3 "Bot status" line and the grouped help in pages,
and other players their own help; a customised `messages.discord2fa-command.help-message` or
`v4-messages.general.player-help-message` is shown instead, followed by one line about the new commands.
Aliases of `/discord2fa`: `/dc2fa`, `/dca` (both v3) and `/d2fa`. `add`, `remove`, `info`,
`untrust` and `backup <player>` also work for offline players; `release` needs the player online.
`add` for a player who never joined uses the Mojang UUID when the server can look it up, or, on an
offline-mode server that is not behind a proxy, the UUID of exactly that spelling of the name (case matters);
otherwise it says why it cannot resolve the player. *(A7)* When a player with the same name in another letter case
has played before, it says so and offers that spelling instead.

| Permission | Default | Meaning |
|---|---|---|
| `discord2fa.admin` | op | admin subcommands (as in v3) |
| `discord2fa.required` | false | must have 2FA; held until an admin adds them *(A7)* |
| `discord2fa.alwaysask` | false | the trusted IP never applies: every login is approved on Discord (give it to staff groups) |
| `discord2fa.bypass` | false | never challenged; **overrides** `required` and `alwaysask`. A wildcard grant (`*`, `discord2fa.*`) in a permission plugin may include it: negate `discord2fa.bypass` for staff groups. A linked player who skips the check this way is logged |

A held player can run only `/auth`, the commands in `canceled-events.command-use.whitelisted-commands` and, while they
must enable 2FA, `/discord2fa enable`. Admin subcommands are blocked while held (even if whitelisted), so a stolen
password plus op does not let anyone release themselves. Before the AuthMe login only AuthMe's login-step commands
work.

## Configuration reference

Everything, settings and texts, lives in one file, `plugins/Discord2FA/config.yml`, in the Discord2FA 3 layout. The
new v4 settings and the texts of the new features are in a commented block at the end. On start-up, keys missing from
your file are added at its end, with their comments; nothing else in the file is changed or reordered, and the file
is not written at all when nothing is missing. (The file is edited as text, never re-saved through Bukkit's YAML
writer, which on 1.8.8 - 1.16.5 would drop every comment and on newer versions re-format the v3 texts.)

**Discord2FA 3 keys** (same names, same meaning):

| Key | Default | Meaning |
|---|---|---|
| `mysql.enabled` / `host` / `port` / `database` / `username` / `password` / `use-ssl` | `false` / localhost / 3306 / minecraft / root / 1234 / false | MySQL instead of `data.yml`; a value of `enabled` that is not true/false opens no storage and refuses logins (DENY) |
| `bot-token` | `Your token here.` | bot token (never logged); the v3 placeholder counts as "no token" |
| `bot-activity.enabled` / `type` / `value` | `false` / `DEFAULT` / `Minecraft` | bot status; `DEFAULT` (v3) = PLAYING; also LISTENING, WATCHING, COMPETING, STREAMING, CUSTOM_STATUS |
| `auth-countdown` | `60` | seconds to verify before the kick (10-600) |
| `number-of-rights` | `5` | wrong codes before `rights-reached-console-command` and the kick (1-20); remembered for `attempt-window-minutes`, while used up code entry is locked and only Approve or a backup code works |
| `rights-reached-console-command` | `''` (v3: `tempban %player% 20m 2FA Failed`) | console command(s) when the rights are used up (only wrong codes count; a timeout no longer costs a right); a text or a list. `%player%` = name, `%ip%` = that login's IP (only a public IP; commands using `%ip%` are skipped otherwise). Without a login plugin or online mode `%player%` may be the owner's account, typed by a stranger: prefer `%ip%`. The console warns once at start-up / reload when an entry uses `%player%` |
| `check-for-updates` | `true` | one request to SpigotMC at start-up; logs a line if a newer version exists |
| `generate-new-code-always` | `true` | `false`: the same code on the next login, as in v3, but for at most `attempt-window-minutes` |
| `auto-verification` | `true` | trusted IP: skip the check from a recently verified IP (not for `discord2fa.alwaysask`) |
| `code-length` | `6` | characters of the code (4-10); v3's spelling `code-lenght` is still read, `code-length` wins if both are there |
| `code-type` | `NUMERIC` | `NUMERIC`, `ALPHANUMERIC` or `ALPHABETIC` (letters are upper case; `/auth` ignores the case) |
| `authme-support` | `true` | wait for the AuthMe login (restart to change) |
| `authentication-for-players.enabled` | `false` | players may enable / disable 2FA themselves (`/discord2fa enable`) |
| `logs.enabled` / `logs.admin-ids` | `true` / `[]` | Discord user IDs that get a DM about verifications; the v3 example id is ignored |
| `canceled-events.*.whitelisted-*` | `[auth]` for commands, `[PHYSICAL]` for interact, else `[]` | what a player waiting for verification may still do (exact chat words, materials, blocks, actions, inventory types). The `cancel: false` switches are **not** honoured: a waiting player is always restricted |
| `messages.*`, `logs.player-*`, `authentication-for-players.successfully-confirmed` | v3 texts | see "Messages" below |

`loginsecurity-support` is ignored (the hook was removed; the console says so once when it is `true`).

**New in v4** (appended at the end of the file):

| Key | Default | Meaning |
|---|---|---|
| `server-name` | `My Minecraft Server` | shown in the Discord message |
| `verification-mode` | `BOTH` | `BUTTON`, `CODE` or `BOTH` |
| `attempt-window-minutes` | `30` | wrong codes are remembered this long, across rejoins |
| `denied-console-commands` | `[]` | console commands after Deny, `%ip%` = the denied login's IP (only a public IP). `%player%` is the **owner's** account (the owner pressed Deny): punish `%ip%`, not `%player%` |
| `auto-verification-hours` | `24` | how long an IP stays trusted |
| `on-bot-unavailable` | `DENY` | player with 2FA while the bot is offline: `DENY` = backup code only, `ALLOW` = let in (v3 behaviour, logged) |
| `on-storage-failure` | `DENY` | player data cannot be loaded: `DENY` = refuse the login, `ALLOW` = treat as without 2FA |
| `link-code-expiry-minutes` | `5` | lifetime of the `/discord2fa enable` code (restart to change) |
| `discordsrv-links` | `false` | use DiscordSRV links for players without their own |
| `fallback-channel-id` | `''` | channel for login requests whose DM failed; empty = none |
| `logs-channel-id` | `''` | a channel for the same messages as `logs.admin-ids` |
| `log-events.*` | `true` | `verified`, `wrong-code`, `attempts-exhausted`, `denied` |
| `bedrock-policy` | `STAFF_ONLY` | `EXEMPT` (never checked), `REQUIRE` (like Java players) or `STAFF_ONLY` (a Bedrock player with 2FA is always checked; one without is held to enable it only with `discord2fa.required` / `alwaysask`); an unreadable value counts as `REQUIRE` |
| `proxy-acknowledged` | `false` | set to `true` once every backend of your proxy network is secured; shortens the start-up warning (protection is never switched off) |
| `bot-dm-pacing.interval-millis` / `max-in-flight` | `250` / `3` | how fast DMs are opened in a join burst (100-5000 ms, 1-10) |
| `bot-proxy.type` / `host` / `port` / `username` / `password` | `NONE` / `''` / `1080` / `''` / `''` | outbound proxy for the bot: `NONE`, `HTTP` or `SOCKS5` (see below; restart to change) |
| `storage-load-timeout-seconds` | `5` | wait for a player's data at login (1-30) |
| `mysql-pool-size` | `4` | database connections (1-20) |
| `hold-style` | `SIT` | `SIT` (invisible armor stand, as in v3) or `FREEZE` |
| `metrics` | `true` | bStats (plugin id 8019) |
| `chat-spacing` | `true` | one empty line between two messages of Discord2FA in a player's chat (see "Look and feel") |
| `reminder-style` | `COMPACT` | `COMPACT` (full instruction once, then short lines) or `V3` (the full text at every reminder) |
| `reminder-interval-seconds` | `20` | seconds between chat reminders (5-120); the action bar still counts every second |
| `titles` / `sounds` | `true` / `true` | a title when the check starts and when it is passed; a sound on success and on a wrong code |

### Look and feel

Discord2FA 4 keeps the v3 texts and adds presentation on top, all switchable:

- **Spacing** (`chat-spacing: true`): every message of Discord2FA (the login check, a reminder, the answer to
  `/auth`, the success text, a notice such as "no backup codes", a help page, a command answer) is one block, and two
  blocks are separated by exactly one empty line. Text inside a block is not changed, except that a Discord2FA 4 line
  added to a v3 text (for example "Or press Approve") takes the v3 text's indent. The login check's text comes after
  the server's "joined the game" line, never glued to it (the player is held from the first moment all the same).
- **Reminders** (`reminder-style: COMPACT`, `reminder-interval-seconds: 20`): the full instruction comes once when the
  check starts; after that one short line every 20 seconds (at 40 and 20 seconds left with the default 60-second
  countdown). Where the server has an action bar (1.9 and newer) the last seconds are counted there only. On 1.8 the
  short line carries the seconds, plus one line 10 and 5 seconds before the end. `V3` repeats the full
  `format-2` text at every reminder, as v3 did.
- **Clickable chat**: in the v3 colours (gold, white, dark grey; green only on button labels). A command inside a
  sentence is white and underlined (`style.command`); the commands of the help pages are white, not underlined
  (`style.command-list`), and a dark grey "Click a command to use it." closes each help page for players who can click.
  Actions are buttons like `[Copy]`, `[Next page]`, `[Replace codes]`, `[Get backup codes]`; codes are bold white with a
  `[Copy]` button where the client can copy. Every clickable thing has a hover text. The look comes from
  `v4-messages.style` (`command`, `command-list`, `button`, `button-label`, `secret`) and the labels from
  `v4-messages.button`. Players who cannot click (Bedrock, a server without chat components, the console) get the
  plain text that says what to type; nothing there looks like a button.
- **Every command in a message can be clicked**: wherever a chat message (v3 or v4, default or your own words) mentions
  `/auth`, `/dcauth` or `/discord2fa` (also `/dc2fa`, `/dca`, `/d2fa`) with its subcommand, a click puts that command
  into the chat box (never runs it; `<code>`, `<player>` and other placeholders are left for the player to type).
  Other plugins' commands are left alone.
- **Titles and sounds** (`titles: true`, `sounds: true`): a title "Discord 2FA / Check your Discord messages" when the
  check starts and a short one on success (texts: `v4-messages.title`, empty = none), a sound on success and on a wrong
  code. Not for Bedrock players.

To get the v3 behaviour back:

```yaml
chat-spacing: false
reminder-style: V3
reminder-interval-seconds: 10
titles: false
sounds: false
```

### Messages

The v3 texts keep their v3 keys, colours, `%nl%` line breaks and placeholders (`%player%`, `%code%`, `%rights%`,
`%countdown%`, `%seconds%`, `%left%`, `%list%`, `%id%`, `%codes%`): `messages.auth-message.format-1` is the hold
message, `format-2` the countdown reminder, `messages.kick-message` the timeout kick, `messages.discord-message` the
first line of the login DM, `messages.event-messages.*` the texts for blocked commands, chat, drops, breaking and
placing (other blocked actions are silent, as in v3), `logs.player-*` the admin DMs. Texts you changed in v3 stay as
you wrote them. A few v3 default texts had typos; the default file of v4 corrects them (your file is not touched),
see `docs/v4-notes/A4.md`. The texts of the new features are under `v4-messages:` in the same style. An empty text
(`''`) sends nothing; a key with no value at all (`kick-message:`) is left as it is in the file and the default text
is used. A failed Discord message always shows `messages.msg-send-failed` first, then the reason. `%rights%` in
`kick-message` is the number of rights still left in that login. Three v3 texts belong to v3's old "type your Name#1234 in the chat" enrolment, which v4 does not
have: `player-auth-enter-discord`, `player-auth-timeout` and `authentication-for-players.confirm-your-account` are
kept in the file but not used.

`/discord2fa reloadConfig` applies everything except the bot token, activity, DM pacing and proxy, the MySQL
settings, the link-code lifetime, `authme-support`, switching `discordsrv-links` on, `metrics`, and the Discord slash
command descriptions; the console lists which of those changed.

**MySQL 8:** with `use-ssl: false` and the default `caching_sha2_password` authentication, MySQL Connector/J 8
typically refuses the connection ("Public Key Retrieval is not allowed"). Use SSL, or a database user with
`mysql_native_password`. Discord2FA does not enable public key retrieval because it weakens protection against a
man in the middle. (From documentation, not tested here.) The JDBC driver is the one your server ships.

### Behind BungeeCord or Velocity

Discord2FA has no proxy plugin in 4.0. It detects a proxy backend at start-up from `spigot.yml`
(`settings.bungeecord`) and from Paper's Velocity settings (`config/paper-global.yml` → `proxies.velocity.enabled`,
or `paper.yml` → `settings.velocity-support.enabled` on older Paper), and prints a warning block on every start
until `proxy-acknowledged: true`. What you must do:

1. Install Discord2FA on **every** backend, all using the same MySQL database (`mysql.enabled: true`).
2. Make sure no backend can be reached except through the proxy (bind it to `127.0.0.1` or a private address, or
   firewall its port). The plugin additionally warns when an offline-mode backend listens on a public address.
3. Use IP forwarding (BungeeCord `ip_forward`, Velocity modern forwarding), otherwise every player has the proxy's IP
   (a private or loopback address is never trusted anyway).
4. **AuthMe on an auth server that sends players on** (AuthMe `Hooks.bungeecord: true` and `Hooks.sendPlayerTo:
   lobby`): AuthMe moves the player about half a second after its login, before the Discord approval. Discord2FA
   must run on the destination server as well, or turn that AuthMe option off. The plugin reads these two AuthMe keys,
   warns at start-up and lists it in `/discord2fa setup`.

The Paper file and key names come from Paper's documentation, not from an API the build can check; a server that
keeps its Paper config elsewhere is reported as "no Velocity".

### When Discord is blocked: `bot-proxy`

Some networks block Discord (measured on one Turkish ISP: the DNS answers with a block address and connections to
Discord's real address are reset). The bot can go through a proxy for **both** its REST requests and its gateway
connection:

```yaml
bot-proxy:
  type: SOCKS5        # or HTTP
  host: 203.0.113.10  # prefer an IP address here
  port: 1080
  username: ''        # optional
  password: ''
```

- **SOCKS5** is what works where DNS answers are falsified: the bot sends Discord's host names to the proxy
  unresolved (remote DNS). The plugin speaks SOCKS5 itself through a small bridge on `127.0.0.1` (random secret,
  Discord hosts only), because the websocket library and the JDK's own SOCKS support could not do authentication
  and remote DNS without changing JVM-wide settings.
- **HTTP** proxies (with `CONNECT`) also resolve Discord's names on the proxy side.
- The **proxy's own host name** is still resolved by the server's DNS: write an IP address if your resolver cannot
  be trusted.
- The proxy must reach `discord.com` and `gateway.discord.gg` on port 443. A proxy does not help players who cannot
  open Discord themselves; they need backup codes.
- Honest caveat: the proxy path is tested offline against a fake SOCKS5 server, not yet against a real proxy and the
  real Discord.

## AuthMe

Keep `authme-support: true` (the default). A change of this key takes effect only after a restart;
`reloadConfig` says so. The order for a linked player, or one with `discord2fa.required`:

1. **Join.** The player is frozen from the first tick, without a seat or a countdown and without any Discord2FA
   text. Only AuthMe's login commands work: `/login`, `/register`, `/email`, `/captcha`, `/totp`, `/verification`.
   `/auth` is refused by AuthMe at this point.
2. **AuthMe login.** This can be `/login`, `/register` with auto-login, a session resume, `/authme forcelogin`,
   AuthMe 6's pre-join dialog, or `/2fa code` for AuthMe TOTP users. The Discord2FA countdown does not run before
   this. A player who idles here is kicked by AuthMe's own `loginTimeout`.
3. **Discord step.** *(this build)* It starts two ticks after AuthMe's login, after AuthMe's teleport and welcome
   text, with a short "step 2" line. Then come the seat, the countdown and the Discord DM. Only `/auth` and the
   commands in `canceled-events.command-use.whitelisted-commands` work.
4. **Approve, code or backup code.** The player is free where they stand.

Things to know:

- **Total hold time** is AuthMe's `loginTimeout` plus `auth-countdown`. The two timers run one after the other.
- **`/logout` and then `/login` in the same connection** are not checked on Discord again: the connection is
  already verified.
- **AuthMe TOTP plus Discord2FA means three steps**: the password, the authenticator code (`/2fa code`), then
  Discord. This works and runs in that order, but it means two second factors. Choose one of them for your players.
- **`authme-support: false` with AuthMe installed.** Before this build the player was stuck: Discord2FA blocked
  `/login` and `/register`, and AuthMe blocked `/auth`. *(This build)* now logs a warning and lets AuthMe's login
  commands through for held players. Still, set the key to `true`. With `authme-support: true` and no AuthMe, the
  console says so in one line and the check starts at join.
- **AuthMe on an auth server with `Hooks.sendPlayerTo`**: see "Behind BungeeCord or Velocity".
- **Checked at run time** with the pre-A5 build, the bot offline and the backup-code path:
  - AuthMe 5.6.0-legacy on Paper 1.8.8 and 1.12.2
  - AuthMe 5.6.0 on 1.16.5
  - AuthMe 5.7.0 on 1.20.4 and 1.21.11
  - AuthMe 6.0.1-Paper on 1.21.11, including its pre-join dialogs
  - TOTP and session resume on 1.8.8 and 1.21.11

  The two-tick delay of this build has not been re-run against AuthMe 6.0.1. Details:
  `docs/v4-notes/COMPAT-AUTHME.md`.

## DiscordSRV

**Use a separate bot for Discord2FA**: an application of its own in the Discord developer portal. Failures and
rate limits then stay apart, DMs do not mix, and no DiscordSRV add-on can register a command with the same name.
Discord2FA needs no privileged intent; DiscordSRV needs two. Invite both bots to your Discord server, since
Discord2FA can only DM players it shares a server with.

**One shared bot token also works.** This was checked live: both plugins connect, an Approve press is answered
once, DiscordSRV's DM link flow keeps working, and Discord2FA's global `/link` survives DiscordSRV's start-up (which
rewrites only guild commands). The caveats:

- Both plugins DM the player in **one DM channel**. Text the player types there goes to DiscordSRV, which answers
  with its "invalid code" replies.
- The bot's **presence** is DiscordSRV's: both set an activity, and the last one wins.
- REST rate limits are shared. If DiscordSRV hits one, it logs a message about "multiple DiscordSRV instances on
  the same token" that does not apply here.
- A token reset stops both plugins at once.
- *(This build)* Discord2FA answers only its own global `/link`, not a guild command named `link` that an add-on
  registers.

**Reusing DiscordSRV links (`discordsrv-links: true`).** A DiscordSRV account link then counts as a Discord2FA link
for players who have no link of their own. How it behaves:

- The player's own Discord2FA link always wins.
- The DiscordSRV link is read at every login and kept for that session.
- Requires DiscordSRV 1.27 or newer (1.29 and 1.30 tested). *(This build)* An older DiscordSRV is refused with one
  console line.
- *(This build)* While DiscordSRV is disabled, still starting or not connected, only players seen with a DiscordSRV
  link before are refused, with their own kick message. **Everyone else joins without a Discord check** (fail-open:
  a DiscordSRV link made since their last login cannot be seen). *(A7)* Each such join is logged as a warning, and
  that player cannot enable 2FA themselves in that login, so an own link is never made in exactly the window in
  which the DiscordSRV link could not be checked. A player whose link comes from DiscordSRV cannot replace it with an
  own link either. The console and `/discord2fa setup` show the state.
- *(A7)* One "not linked" answer of DiscordSRV no longer forgets a player's DiscordSRV link: the first one only
  removes the trusted IP, the same answer on a second login forgets the link (with the backup codes made under it).
  A value that is not a Discord id counts as a failed lookup.
- *(This build)* When the Discord account behind a player's login changes (own link or DiscordSRV link), that
  player's trusted IP and backup codes are cleared.

A DiscordSRV link proves less than a Discord2FA link:

- DiscordSRV's link codes have 4 digits, never expire on its file storage, and can be guessed by DM.
- Staff can move links with `/discord link`.
- **On an offline-mode server** DiscordSRV's "require linked account to play" puts a fresh link code into the kick
  message of anyone who connects under a name, before any password. Whoever sends that code first becomes the
  Discord approver for that name.

So do not enable `discordsrv-links` on offline-mode servers. Use Discord2FA's own linking there. *(This build)* The
console warns when you do. Details: `docs/v4-notes/COMPAT-DISCORDSRV.md`.

## Making 2FA mandatory for staff

1. Add each staff member: `/discord2fa add <player> <Discord name>` (pick from the list), the ID form,
   or `... code` for a link code you pass on privately.
2. Give your staff groups the permission `discord2fa.required`. A staff member without a link is then held at
   every join until an admin adds them *(A7: they cannot link themselves)*: no movement, chat or commands except
   `/auth` and your whitelisted commands. Online admins are told who waits, with `[Add]`.
3. Optional: also give `discord2fa.alwaysask`. Every staff login then needs a fresh Discord approval, even from a
   trusted IP.
4. Make sure no staff group gets `discord2fa.bypass`, which overrides both. Negate it where a wildcard (`*`,
   `discord2fa.*`) would grant it.

*(A7)* Self-linking is trust on first use, so it is not offered to staff: whoever knew a staff password could
otherwise make himself the approver. Normal players can still enable 2FA themselves while
`authentication-for-players.enabled` is `true`; every such link is announced to online admins and the `logs`
channel with `[Undo]`.

## Compatibility

Spigot and Paper (and forks) **1.8.8 through 26.x**, Java **8u252 or newer**. Folia is not supported. The plugin is
compiled against the 1.8.8 API; every server API it uses is checked against the real API jars of 1.8.8, 1.12.2,
1.16.5, 1.20.4, 1.21.11 and 26.3 at every build (`docs/v4-notes/version-matrix.md`).

| | 1.8.8 | 1.12.2 | 1.16.5 | 1.20.4 | 1.21.11 | 26.3 |
|---|---|---|---|---|---|---|
| Loads and enables on Paper (pre-hardening jar) | yes (Java 8) | yes (Java 8) | yes (Java 8) | yes (Java 21) | yes (Java 21) | yes (Java 25) |
| Full flow with a real bot and client (pre-hardening jar) | not yet | not yet | not yet | not yet | not yet | yes: hold, DM, approve, timeout |
| Hardening features (this build) | unit tests only | unit tests only | unit tests only | unit tests only | unit tests only | unit tests only |
| Freeze (move, chat, commands, blocks, inventory, drop, interact, damage) | yes | yes | yes | yes | yes | yes |
| Item pickup blocked | yes (`PlayerPickupItemEvent`) | yes | yes | yes | yes | yes |
| Off-hand swap blocked | no off hand | yes | yes | yes | yes | yes |
| Commands hidden from a held player's tab list | no (still blocked when run) | no (still blocked) | yes | yes | yes | yes |
| Seat flags | invisible, marker, no gravity; damage to the stand is cancelled | + invulnerable, silent | all flags | all | all | all |
| Seat cleanup after a crash | metadata + `seats.ledger` file + chunk-load sweep | scoreboard tag + chunk-load sweep | tag, non-persistent stand | same | same | same |
| Leaving the seat | re-seated one tick later | re-seated one tick later | dismount cancelled | dismount cancelled | dismount cancelled | dismount cancelled |
| Countdown | chat | chat + action bar | chat + action bar | same | same | same |
| `&#RRGGBB` colours | removed | removed | shown | shown | shown | shown |
| Proxy detection: spigot.yml through the API | yes | yes | yes | yes | yes | yes |
| Proxy detection: Paper Velocity file | no Velocity support in that Paper | no Velocity support in that Paper | `paper.yml` | `config/paper-global.yml` | same | same |

"yes" in the feature rows means: checked statically against that version's API and covered by unit tests; the seat
look in particular has not been confirmed on a real client yet.

AuthMe: 5.6 (compile target), 5.7 and 6.x checked against their jars; the ReReloaded fork by its source.
DiscordSRV: 1.29 and 1.30 checked against their jars. Floodgate: API 2.2.4 checked against its jar; without Floodgate
on the server (for example only on the proxy) Bedrock players are recognised by Floodgate's UUID format.

## Security details

- Codes come from `SecureRandom` and are compared in constant time. The token, codes, backup codes and clear-text
  IPs are never logged. SQL uses prepared statements only. No Discord ID is hard-coded; there is no telemetry other
  than bStats.
- Stored data is keyed by UUID. IPs are stored as SHA-256 with a per-server salt. New backup codes are stored as
  salted SHA-256; codes created before this version keep their unsalted hash and still work until regenerated. The
  salt is stored with the data (`data.yml` `meta.salt` / `d2fa_meta`): it makes one server's hashes useless on
  another and stops precomputed tables, but not a targeted brute force of a leaked file. New codes have 10
  characters of 22 symbols, about 2^44.6 possibilities; codes made before this build have 34 symbols, about 2^51.
  If the salt is lost, salted backup codes stop working: generate new ones.
- Servers normally write every command a player types to the log (`... issued server command: /auth ...`).
  *(This build)* Discord2FA installs a log filter that replaces the argument of `/auth` and `/dcauth` (also
  `/discord2fa:auth`, any letter case) with `***`. It is the same approach AuthMe uses for `/login`: a log4j filter
  on the root logger, with a `java.util.logging` fallback. It covers the console and `logs/latest.log`. Checked:
  - Paper 1.8.8, 1.16.5 and 1.21.11 with a real player.
  - Paper 26.3 with log lines written by a test plugin, because no client can join 26.3 headless.

  With the filter removed, the codes appeared in clear text. If the filter cannot be installed, the console says so
  in one line. Then set `commands.log: false` in `spigot.yml`, or treat server logs as sensitive. A code that let
  the player in is used up. A code typed while nothing was pending, or twice within a second, stays valid. Other
  plugins that log commands themselves (for example command-spy or audit plugins) are not covered.
- Discord2FA's own console lines do not show full IP addresses: the bot proxy's address is not printed, and
  addresses in MySQL or network error texts are masked like in the approval message (`203.0.x.x`); a MySQL host
  *name* is still shown. Lines written by the bundled libraries (JDA, HikariCP) and stack traces of unexpected
  errors may still contain host names or addresses: check before you paste a log in public.
- The bot only ever needs to share a Discord server with your players; it is invited with no permissions. The
  optional notification and fallback channels need "View Channel" and "Send Messages" there.

## Migrating from v3

Replace the v3 jar with the v4 jar and start the server. Nothing has to be converted.

- **`config.yml` is used as it is.** No backup copy, no conversion, no renamed key. Every v3 key keeps its meaning
  (`auth-countdown`, `number-of-rights`, `rights-reached-console-command`, `generate-new-code-always`,
  `auto-verification`, `code-lenght`, `code-type`, `authme-support`, `mysql.*`, `bot-activity.*`,
  `authentication-for-players.*`, `logs.*`, `canceled-events.*`) and your texts under `messages:` stay. The new
  settings and texts are appended at the end of the file on the first start (with an explanatory comment block);
  every byte above them stays the same. `code-lenght` keeps working: v4's default file spells it `code-length`, and
  `code-length` is not added to a file that has `code-lenght`.
- What v4 does differently with a v3 key, for security (also written in the comment block and said once in the
  console where it applies): `canceled-events.*.cancel: false` is not honoured (a waiting player is always
  restricted; the whitelists still work); the v3 example id `324289979188510730` in `logs.admin-ids` is ignored;
  `auth-countdown` 10-600, `number-of-rights` 1-20 and `code-length` 4-10 are enforced; `auto-verification` trust
  expires after `auto-verification-hours` (24) and is never given to shared or private addresses;
  `generate-new-code-always: false` keeps a code for at most `attempt-window-minutes`; ALPHANUMERIC / ALPHABETIC
  codes are upper case; backup codes are never shown in the console; `loginsecurity-support` is ignored.
- **Commands keep their v3 names** (`addToVerifyList`, `removeFromVerifyList`, `verifyList`, `removeFromCheck`,
  `generateBackupCodes`, `reloadConfig`, `enable`, `disable`) and the aliases `/dc2fa` and `/dca`; the permission is
  still `discord2fa.admin`. New: `status`, `info`, `untrust`, `setup`, the alias `/d2fa`, and the short names
  (`add`, `remove`, `list`, `backup`, `release`, `reload`, `link`, `unlink`), which *(A7)* are the ones shown in help,
  hints and buttons; the long names keep working.
- **`enable` works differently**: v3 asked for `Name#1234` in the chat, which Discord's new user names broke. v4
  shows a code; the player runs `/link code:<code>` in Discord. It still needs `authentication-for-players.enabled:
  true` (the v3 default is `false`: then admins add players with `addToVerifyList`).
- Player links are imported once, before anyone can join: `database.yml` (renamed to `database-v3-imported.yml`)
  or, if v3 used MySQL, the `2fa` table (left untouched). Names are turned into UUIDs; names that cannot be resolved
  yet are kept in `database-v3-pending.yml` and retried at every start (never overwriting a link made meanwhile).
- **IPs are not imported; v3 backup codes are** (stored hashed like v4's own, so the codes players wrote down keep
  working). v3 made them with a weak random generator and `code-lenght` characters: players should create new ones
  with `/discord2fa generateBackupCodes`. Every player is challenged at their first v4 login. `on-bot-unavailable`
  (new) defaults to `DENY` (v3 let players in while the bot was down): a Discord outage keeps players with 2FA out
  unless they use a backup code, an admin runs `/discord2fa removeFromCheck <player>`, or you set `ALLOW` (the v3
  behaviour). Backup codes of players kept in `database-v3-pending.yml` are not imported (that file never holds codes).
- The login DM now has Approve / Deny buttons as well as the code (`verification-mode: BOTH`), and a second line
  with the server, masked IP and time.
- A server that used MySQL in v3 but switches to `mysql.enabled: false` in v4 imports only `database.yml`, not the v3
  MySQL table.
- v3 links of Floodgate (Bedrock) players were stored under the name without Floodgate's prefix; v4 cannot map them
  to the Bedrock account reliably. Re-add Bedrock players with `/discord2fa addToVerifyList` after the upgrade.
- The LoginSecurity hook was removed: the Discord check now starts at join, before the LoginSecurity password (the
  console warns if v3 had `loginsecurity-support: true`). `AuthCompleteEvent` and `AuthFailEvent` stay in the same
  package with the same v3 constructors.
- The v4 snapshots before this layout (`language`, `messages_en.yml` / `messages_tr.yml`, `bot.token`,
  `verification.*` and so on) are gone; such a file is not converted. Delete it and start again from the default.

## Privacy

bStats (if `metrics: true`) reports the standard bStats data plus: storage type, verification mode, hold style,
language (always `en` now) and the hooks in use. The update check (if `check-for-updates: true`) sends one HTTPS request to
`api.spigotmc.org` without any data.

## Building from source

JDK 17 and Maven 3.9:

```
mvn -B -ntp clean package
```

The jar is `target/Discord2FA-4.0.0-SNAPSHOT.jar` (about 13 MB; JDA, OkHttp, HikariCP, bStats and their
dependencies are shaded and relocated under `io.github.eylexlive.discord2fa.libs`). The build compiles for Java 8,
runs the unit tests (no server, network or token needed), and then checks the shaded jar: every class file is Java 8
bytecode or older, every library is relocated, no Java 9+ API is referenced, and every server API used exists (or is
handled as absent) on each version of the matrix. AuthMe comes from `repo.codemc.org`, DiscordSRV from
`nexus.scarsz.me` and the Floodgate API from `repo.opencollab.dev`; if one of these hosts is down, a clean build
fails.

## Roadmap

Candidates for 4.1 (not in 4.0):

- TOTP (authenticator app) as a second factor without Discord.
- A small Velocity / BungeeCord gate companion, so a proxy network is protected in one place.
- Discord approval for dangerous commands (`/op`, `/stop`, permission changes).
- SQLite as the default store.

Explicitly not planned: Components V2 DMs (their phone notifications are empty), OAuth MFA checks or linked roles,
an HTTP interactions endpoint, passkeys, a hosted shared bot.

## What has been tested

- **By the build:** 800+ unit tests (no server, network or token), Java 8 bytecode and API checks, relocation, the
  per-version API matrix, and the bundled `config.yml` plus the migration of the real v3 default `config.yml` run with
  the YAML implementation of every matrix version (identical results to 1.8.8).
- **On real servers (pre-hardening build, by the maintainer's test runs):** the plugin loads and enables without
  errors on Paper 1.8.8, 1.12.2, 1.16.5, 1.20.4, 1.21.11 and 26.3; on Paper 26.3 with a real bot and a vanilla
  client: admin link, hold in the join tick, action-bar countdown, approval DM in about a second, timeout kick with
  the DM edited, approve with the DM edited and the trusted IP stored.
- **Not tested yet:** the Discord2FA 3 layout of this build (one `config.yml`, v3 texts, v3 command names, appending
  the new keys to a v3 file) on a real server and with a real client (unit tests and a per-version YAML check only);
  every hardening feature on a real server or with the real Discord (connection binding under a
  real duplicate login, proxy detection on real proxy setups, the test DM and its error codes, the fallback channel
  post and its buttons, `/discord2fa setup` against a live bot, Floodgate players, the outbound HTTP/SOCKS5 proxy
  against a real proxy and the real Discord); the seat's look on each version; MySQL against a real database; button
  clicks on versions other than 26.3. AuthMe was run with the pre-A5 build and the bot offline (see "AuthMe");
  DiscordSRV was run with the pre-A5 build against a simulated-ready DiscordSRV, and the shared bot token was checked
  live (see "DiscordSRV"). A real client clicking the new chat lines (copy, run, suggest) has not been tested. The
  detailed lists are in `docs/v4-notes/H.md`, `docs/v4-notes/I.md`, `COMPAT-AUTHME.md`, `COMPAT-DISCORDSRV.md`,
  `COMPAT-CLICK-AND-FLOW.md` and `A5-B.md`.

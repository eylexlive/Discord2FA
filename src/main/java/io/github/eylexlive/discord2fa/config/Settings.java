package io.github.eylexlive.discord2fa.config;

import io.github.eylexlive.discord2fa.core.Java8;
import org.bukkit.configuration.ConfigurationSection;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Typed, immutable snapshot of {@code config.yml} (spec amendment A4: the Discord2FA 3 layout plus the appended v4
 * keys; the paths are in {@link ConfigKeys}). A reload creates a new instance; components receive
 * a {@code Supplier<Settings>} and read it each time they need a value, so they always see the latest snapshot.
 *
 * <p>Ownership: the record shape, {@link #defaults()} and the nested records are package F's contract. Parsing
 * ({@link #load(ConfigurationSection, java.util.logging.Logger)}) is package D's.
 *
 * <p>Every value is already validated and clamped by {@code load}: callers never re-check ranges.
 *
 * @param language          always {@code en} since A4 (the {@code language} key and the translated message files
 *                          were removed; texts live in {@code config.yml}); kept for the bStats chart
 * @param serverName        shown in the Discord login message
 * @param bot               bot settings
 * @param verification      challenge settings
 * @param codeLength        characters of the code, 4..10 ({@code code-length}, v3 spelling {@code code-lenght})
 * @param trustedIp         trusted IP settings
 * @param onBotUnavailable  {@code on-bot-unavailable}
 * @param onStorageFailure  {@code on-storage-failure}
 * @param linking           self-link settings
 * @param authMeHook        {@code authme-support}
 * @param discordSrvLinks   {@code discordsrv-links}
 * @param notifications     admin notification settings
 * @param storage           storage settings
 * @param allowedCommands   {@code canceled-events.command-use.whitelisted-commands}, lower-case, no leading '/'
 * @param holdStyle         {@code hold-style} (spec 5.3.1): {@link HoldStyle#SIT} (default) or
 *                          {@link HoldStyle#FREEZE}; an unknown value falls back to SIT with one warning
 * @param checkForUpdates   {@code check-for-updates}
 * @param metrics           {@code metrics}
 * @param fallbackChannelId {@code fallback-channel-id} (spec A3.3): text channel for the approval request
 *                          when the DM cannot be delivered; empty = none
 * @param bedrockPolicy     {@code bedrock-policy} (spec A3.5), default {@link BedrockPolicy#STAFF_ONLY}
 * @param proxyAcknowledged {@code proxy-acknowledged} (spec A3.2), default false
 * @param codeType          {@code code-type} (v3): NUMERIC (default), ALPHANUMERIC, ALPHABETIC
 * @param generateNewCodeAlways {@code generate-new-code-always} (v3), default true
 * @param whitelists        the v3 {@code canceled-events.*} whitelists (the command whitelist is
 *                          {@code allowedCommands})
 */
public final class Settings {
    private final String language;
    private final String serverName;
    private final Bot bot;
    private final Verification verification;
    private final int codeLength;
    private final TrustedIp trustedIp;
    private final FailurePolicy onBotUnavailable;
    private final FailurePolicy onStorageFailure;
    private final Linking linking;
    private final boolean authMeHook;
    private final boolean discordSrvLinks;
    private final Notifications notifications;
    private final StorageSettings storage;
    private final List<String> allowedCommands;
    private final HoldStyle holdStyle;
    private final boolean checkForUpdates;
    private final boolean metrics;
    private final String fallbackChannelId;
    private final BedrockPolicy bedrockPolicy;
    private final boolean proxyAcknowledged;
    private final CodeType codeType;
    private final boolean generateNewCodeAlways;
    private final Whitelists whitelists;
    /** A6: chat spacing, reminder style and interval, titles, sounds (set with {@link #withPresentation}). */
    private Presentation presentation = Presentation.DEFAULTS;

    /** Settings with the hardening values at their defaults (no fallback channel, STAFF_ONLY, not acknowledged). */
    public Settings(String language, String serverName, Bot bot, Verification verification, int codeLength, TrustedIp trustedIp, FailurePolicy onBotUnavailable, FailurePolicy onStorageFailure, Linking linking, boolean authMeHook, boolean discordSrvLinks, Notifications notifications, StorageSettings storage, List<String> allowedCommands, HoldStyle holdStyle, boolean checkForUpdates, boolean metrics) {
        this(language, serverName, bot, verification, codeLength, trustedIp, onBotUnavailable, onStorageFailure,
                linking, authMeHook, discordSrvLinks, notifications, storage, allowedCommands, holdStyle,
                checkForUpdates, metrics, "", BedrockPolicy.STAFF_ONLY, false);
    }

    /** Settings with the v3 code and whitelist values at their defaults (NUMERIC, new code always, no whitelists). */
    public Settings(String language, String serverName, Bot bot, Verification verification, int codeLength, TrustedIp trustedIp, FailurePolicy onBotUnavailable, FailurePolicy onStorageFailure, Linking linking, boolean authMeHook, boolean discordSrvLinks, Notifications notifications, StorageSettings storage, List<String> allowedCommands, HoldStyle holdStyle, boolean checkForUpdates, boolean metrics, String fallbackChannelId, BedrockPolicy bedrockPolicy, boolean proxyAcknowledged) {
        this(language, serverName, bot, verification, codeLength, trustedIp, onBotUnavailable, onStorageFailure,
                linking, authMeHook, discordSrvLinks, notifications, storage, allowedCommands, holdStyle,
                checkForUpdates, metrics, fallbackChannelId, bedrockPolicy, proxyAcknowledged, CodeType.NUMERIC, true,
                Whitelists.NONE);
    }

    public Settings(String language, String serverName, Bot bot, Verification verification, int codeLength, TrustedIp trustedIp, FailurePolicy onBotUnavailable, FailurePolicy onStorageFailure, Linking linking, boolean authMeHook, boolean discordSrvLinks, Notifications notifications, StorageSettings storage, List<String> allowedCommands, HoldStyle holdStyle, boolean checkForUpdates, boolean metrics, String fallbackChannelId, BedrockPolicy bedrockPolicy, boolean proxyAcknowledged, CodeType codeType, boolean generateNewCodeAlways, Whitelists whitelists) {
        Objects.requireNonNull(language, "language");
        Objects.requireNonNull(serverName, "serverName");
        Objects.requireNonNull(bot, "bot");
        Objects.requireNonNull(verification, "verification");
        Objects.requireNonNull(trustedIp, "trustedIp");
        Objects.requireNonNull(onBotUnavailable, "onBotUnavailable");
        Objects.requireNonNull(onStorageFailure, "onStorageFailure");
        Objects.requireNonNull(linking, "linking");
        Objects.requireNonNull(notifications, "notifications");
        Objects.requireNonNull(storage, "storage");
        allowedCommands = allowedCommands == null ? Java8.listOf() : Java8.listCopyOf(allowedCommands);
        holdStyle = holdStyle == null ? HoldStyle.SIT : holdStyle;

        this.language = language;
        this.serverName = serverName;
        this.bot = bot;
        this.verification = verification;
        this.codeLength = codeLength;
        this.trustedIp = trustedIp;
        this.onBotUnavailable = onBotUnavailable;
        this.onStorageFailure = onStorageFailure;
        this.linking = linking;
        this.authMeHook = authMeHook;
        this.discordSrvLinks = discordSrvLinks;
        this.notifications = notifications;
        this.storage = storage;
        this.allowedCommands = allowedCommands;
        this.holdStyle = holdStyle;
        this.checkForUpdates = checkForUpdates;
        this.metrics = metrics;
        this.fallbackChannelId = fallbackChannelId == null ? "" : fallbackChannelId;
        this.bedrockPolicy = bedrockPolicy == null ? BedrockPolicy.STAFF_ONLY : bedrockPolicy;
        this.proxyAcknowledged = proxyAcknowledged;
        this.codeType = codeType == null ? CodeType.NUMERIC : codeType;
        this.generateNewCodeAlways = generateNewCodeAlways;
        this.whitelists = whitelists == null ? Whitelists.NONE : whitelists;
    }

    /** @return {@code code-type} (v3) */
    public CodeType codeType() {
        return codeType;
    }

    /** @return {@code generate-new-code-always} (v3) */
    public boolean generateNewCodeAlways() {
        return generateNewCodeAlways;
    }

    /** @return the v3 {@code canceled-events.*} whitelists */
    public Whitelists whitelists() {
        return whitelists;
    }

    /** @return the A6 presentation settings ({@code chat-spacing}, {@code reminder-*}, {@code titles}, {@code sounds}) */
    public Presentation presentation() {
        return presentation;
    }

    /**
     * A6: a copy of these settings with other presentation settings (the constructors keep the defaults, so the
     * many existing call sites need no change).
     *
     * @param p the presentation settings (null = defaults)
     * @return a new snapshot
     */
    public Settings withPresentation(Presentation p) {
        Settings copy = new Settings(language, serverName, bot, verification, codeLength, trustedIp, onBotUnavailable,
                onStorageFailure, linking, authMeHook, discordSrvLinks, notifications, storage, allowedCommands,
                holdStyle, checkForUpdates, metrics, fallbackChannelId, bedrockPolicy, proxyAcknowledged, codeType,
                generateNewCodeAlways, whitelists);
        copy.presentation = p == null ? Presentation.DEFAULTS : p;
        return copy;
    }

    /** @return {@code fallback-channel-id}, empty = none */
    public String fallbackChannelId() {
        return fallbackChannelId;
    }

    /** @return {@code bedrock-policy} */
    public BedrockPolicy bedrockPolicy() {
        return bedrockPolicy;
    }

    /** @return {@code proxy-acknowledged} */
    public boolean proxyAcknowledged() {
        return proxyAcknowledged;
    }

    public String language() {
        return language;
    }

    public String serverName() {
        return serverName;
    }

    public Bot bot() {
        return bot;
    }

    public Verification verification() {
        return verification;
    }

    public int codeLength() {
        return codeLength;
    }

    public TrustedIp trustedIp() {
        return trustedIp;
    }

    public FailurePolicy onBotUnavailable() {
        return onBotUnavailable;
    }

    public FailurePolicy onStorageFailure() {
        return onStorageFailure;
    }

    public Linking linking() {
        return linking;
    }

    public boolean authMeHook() {
        return authMeHook;
    }

    public boolean discordSrvLinks() {
        return discordSrvLinks;
    }

    public Notifications notifications() {
        return notifications;
    }

    public StorageSettings storage() {
        return storage;
    }

    public List<String> allowedCommands() {
        return allowedCommands;
    }

    public HoldStyle holdStyle() {
        return holdStyle;
    }

    public boolean checkForUpdates() {
        return checkForUpdates;
    }

    public boolean metrics() {
        return metrics;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Settings)) {
            return false;
        }
        Settings that = (Settings) o;
        return Objects.equals(language, that.language)
                && Objects.equals(serverName, that.serverName)
                && Objects.equals(bot, that.bot)
                && Objects.equals(verification, that.verification)
                && codeLength == that.codeLength
                && Objects.equals(trustedIp, that.trustedIp)
                && Objects.equals(onBotUnavailable, that.onBotUnavailable)
                && Objects.equals(onStorageFailure, that.onStorageFailure)
                && Objects.equals(linking, that.linking)
                && authMeHook == that.authMeHook
                && discordSrvLinks == that.discordSrvLinks
                && Objects.equals(notifications, that.notifications)
                && Objects.equals(storage, that.storage)
                && Objects.equals(allowedCommands, that.allowedCommands)
                && Objects.equals(holdStyle, that.holdStyle)
                && checkForUpdates == that.checkForUpdates
                && metrics == that.metrics
                && fallbackChannelId.equals(that.fallbackChannelId)
                && bedrockPolicy == that.bedrockPolicy
                && proxyAcknowledged == that.proxyAcknowledged
                && codeType == that.codeType
                && generateNewCodeAlways == that.generateNewCodeAlways
                && whitelists.equals(that.whitelists)
                && presentation.equals(that.presentation);
    }

    @Override
    public int hashCode() {
        return Objects.hash(language, serverName, bot, verification, codeLength, trustedIp, onBotUnavailable, onStorageFailure, linking, authMeHook, discordSrvLinks, notifications, storage, allowedCommands, holdStyle, checkForUpdates, metrics, fallbackChannelId, bedrockPolicy, proxyAcknowledged, codeType, generateNewCodeAlways, whitelists, presentation);
    }

    @Override
    public String toString() {
        return "Settings[language=" + language + ", serverName=" + serverName + ", bot=" + bot
                + ", verification=" + verification + ", codeLength=" + codeLength + ", trustedIp=" + trustedIp
                + ", onBotUnavailable=" + onBotUnavailable + ", onStorageFailure=" + onStorageFailure
                + ", linking=" + linking + ", authMeHook=" + authMeHook + ", discordSrvLinks=" + discordSrvLinks
                + ", notifications=" + notifications + ", storage=" + storage + ", allowedCommands="
                + allowedCommands + ", holdStyle=" + holdStyle + ", checkForUpdates=" + checkForUpdates
                + ", metrics=" + metrics + ", fallbackChannelId=" + fallbackChannelId + ", bedrockPolicy="
                + bedrockPolicy + ", proxyAcknowledged=" + proxyAcknowledged + ", codeType=" + codeType
                + ", generateNewCodeAlways=" + generateNewCodeAlways + ", whitelists=" + whitelists
                + ", presentation=" + presentation + "]";
    }

    /** Placeholder token value shipped in the default config (the v3 text, A4). */
    public static final String TOKEN_PLACEHOLDER = "Your token here.";

    /** The placeholder of the v4 layout before A4 (still treated as "no token"). */
    static final String OLD_TOKEN_PLACEHOLDER = "PUT-YOUR-BOT-TOKEN-HERE";

    /** The only language since A4 (texts live in config.yml). */
    public static final String LANGUAGE = "en";

    /** A6.3: how the chat reminds a waiting player. */
    public enum ReminderStyle {
        /** The full instruction once at the start, then one short line per reminder (default). */
        COMPACT,
        /** The full v3 text at every reminder, as Discord2FA 3 did. */
        V3
    }

    /**
     * A6 presentation settings (all new keys, safe defaults; {@code chat-spacing: false}, {@code reminder-style: V3},
     * {@code reminder-interval-seconds: 10}, {@code titles: false}, {@code sounds: false} give the Discord2FA 3 look).
     */
    public static final class Presentation {
        /** The bundled defaults: spacing on, COMPACT, 20 s, titles and sounds on. */
        public static final Presentation DEFAULTS = new Presentation(true, ReminderStyle.COMPACT, 20, true, true);
        /** The Discord2FA 3 look (README "Look and feel"). */
        public static final Presentation V3_LOOK = new Presentation(false, ReminderStyle.V3, 10, false, false);

        private final boolean chatSpacing;
        private final ReminderStyle reminderStyle;
        private final int reminderIntervalSeconds;
        private final boolean titles;
        private final boolean sounds;

        /**
         * @param chatSpacing             {@code chat-spacing}
         * @param reminderStyle           {@code reminder-style} (null = COMPACT)
         * @param reminderIntervalSeconds {@code reminder-interval-seconds}, clamped to 5 - 120
         * @param titles                  {@code titles}
         * @param sounds                  {@code sounds}
         */
        public Presentation(boolean chatSpacing, ReminderStyle reminderStyle, int reminderIntervalSeconds,
                            boolean titles, boolean sounds) {
            this.chatSpacing = chatSpacing;
            this.reminderStyle = reminderStyle == null ? ReminderStyle.COMPACT : reminderStyle;
            this.reminderIntervalSeconds = Math.max(5, Math.min(120, reminderIntervalSeconds));
            this.titles = titles;
            this.sounds = sounds;
        }

        public boolean chatSpacing() {
            return chatSpacing;
        }

        public ReminderStyle reminderStyle() {
            return reminderStyle;
        }

        public int reminderIntervalSeconds() {
            return reminderIntervalSeconds;
        }

        public boolean titles() {
            return titles;
        }

        public boolean sounds() {
            return sounds;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Presentation)) {
                return false;
            }
            Presentation that = (Presentation) o;
            return chatSpacing == that.chatSpacing && reminderStyle == that.reminderStyle
                    && reminderIntervalSeconds == that.reminderIntervalSeconds && titles == that.titles
                    && sounds == that.sounds;
        }

        @Override
        public int hashCode() {
            return Objects.hash(chatSpacing, reminderStyle, reminderIntervalSeconds, titles, sounds);
        }

        @Override
        public String toString() {
            return "Presentation[chatSpacing=" + chatSpacing + ", reminderStyle=" + reminderStyle
                    + ", reminderIntervalSeconds=" + reminderIntervalSeconds + ", titles=" + titles + ", sounds="
                    + sounds + "]";
        }
    }

    /** {@code code-type} (v3). Letters are upper case so {@code /auth} can ignore the case of the input. */
    public enum CodeType {
        /** Digits only (default). */
        NUMERIC,
        /** Upper-case letters and digits. */
        ALPHANUMERIC,
        /** Upper-case letters only. */
        ALPHABETIC
    }

    /**
     * The v3 {@code canceled-events.*} whitelists: what a player waiting for verification (CHALLENGE hold) may still
     * do. Names are upper case (Bukkit enum names), chat words exact (as in v3). The {@code cancel: false} switches
     * of v3 are not honoured (security, A4 item 5): everything not whitelisted is cancelled.
     *
     * @param chatWords      exact chat messages allowed ({@code chat-use.whitelisted-words})
     * @param dropMaterials  {@code item-drop.whitelisted-materials}
     * @param breakBlocks    {@code block-break.whitelisted-blocks}
     * @param placeBlocks    {@code block-place.whitelisted-blocks}
     * @param clickMaterials {@code inventory-click.whitelisted-materials}
     * @param interactActions {@code player-interact.whitelisted-actions} (Action names, e.g. PHYSICAL)
     * @param inventoryTypes {@code inventory-open.whitelisted-inventory-types}
     */
    public static final class Whitelists {
        /** Nothing whitelisted. */
        public static final Whitelists NONE = new Whitelists(null, null, null, null, null, null, null);

        private final List<String> chatWords;
        private final List<String> dropMaterials;
        private final List<String> breakBlocks;
        private final List<String> placeBlocks;
        private final List<String> clickMaterials;
        private final List<String> interactActions;
        private final List<String> inventoryTypes;

        public Whitelists(List<String> chatWords, List<String> dropMaterials, List<String> breakBlocks,
                          List<String> placeBlocks, List<String> clickMaterials, List<String> interactActions,
                          List<String> inventoryTypes) {
            this.chatWords = chatWords == null ? Java8.<String>listOf() : Java8.listCopyOf(chatWords);
            this.dropMaterials = upper(dropMaterials);
            this.breakBlocks = upper(breakBlocks);
            this.placeBlocks = upper(placeBlocks);
            this.clickMaterials = upper(clickMaterials);
            this.interactActions = upper(interactActions);
            this.inventoryTypes = upper(inventoryTypes);
        }

        private static List<String> upper(List<String> in) {
            if (in == null) {
                return Java8.listOf();
            }
            java.util.List<String> out = new java.util.ArrayList<>();
            for (String s : in) {
                if (s != null && !s.trim().isEmpty()) {
                    out.add(s.trim().toUpperCase(Locale.ROOT));
                }
            }
            return Java8.listCopyOf(out);
        }

        public List<String> chatWords() {
            return chatWords;
        }

        public List<String> dropMaterials() {
            return dropMaterials;
        }

        public List<String> breakBlocks() {
            return breakBlocks;
        }

        public List<String> placeBlocks() {
            return placeBlocks;
        }

        public List<String> clickMaterials() {
            return clickMaterials;
        }

        public List<String> interactActions() {
            return interactActions;
        }

        public List<String> inventoryTypes() {
            return inventoryTypes;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Whitelists)) {
                return false;
            }
            Whitelists w = (Whitelists) o;
            return chatWords.equals(w.chatWords) && dropMaterials.equals(w.dropMaterials)
                    && breakBlocks.equals(w.breakBlocks) && placeBlocks.equals(w.placeBlocks)
                    && clickMaterials.equals(w.clickMaterials) && interactActions.equals(w.interactActions)
                    && inventoryTypes.equals(w.inventoryTypes);
        }

        @Override
        public int hashCode() {
            return Objects.hash(chatWords, dropMaterials, breakBlocks, placeBlocks, clickMaterials, interactActions,
                    inventoryTypes);
        }

        @Override
        public String toString() {
            return "Whitelists[chat=" + chatWords + ", drop=" + dropMaterials + ", break=" + breakBlocks + ", place="
                    + placeBlocks + ", click=" + clickMaterials + ", interact=" + interactActions + ", open="
                    + inventoryTypes + "]";
        }
    }


    /** {@code verification-mode} (spec 5.3.2). */
    public enum Mode {
        BUTTON, CODE, BOTH;

        /** @return true if the DM carries Approve/Deny buttons */
        public boolean usesButtons() {
            return this != CODE;
        }

        /** @return true if a numeric code is generated and DMed */
        public boolean usesCode() {
            return this != BUTTON;
        }
    }

    /**
     * {@code bedrock-policy} (spec A3.5). Bedrock players (Floodgate) are detected by {@code hook.FloodgateHook}.
     */
    public enum BedrockPolicy {
        /** Bedrock players are never challenged and never held to link. */
        EXEMPT,
        /** Bedrock players are treated exactly like Java players. */
        REQUIRE,
        /** Default: Bedrock players are challenged / held only with {@code discord2fa.required} or {@code discord2fa.alwaysask}. */
        STAFF_ONLY
    }

    /** {@code on-bot-unavailable} / {@code on-storage-failure}. */
    public enum FailurePolicy {
        DENY, ALLOW
    }

    /**
     * {@code hold-style} (spec 5.3.1, owner's decision of 22 Nov 2026). The event-level freeze of
     * {@code auth.Restrictions} is ALWAYS active; this only chooses the presentation on top of it.
     */
    public enum HoldStyle {
        /** Additionally seat the held player on an invisible marker armor stand ({@code auth.Seat}), as in v3. */
        SIT,
        /** Freeze only, no entity is spawned. */
        FREEZE
    }

    /**
     * {@code mysql.enabled}. {@link #INVALID} (integration, D.md request R1): the configured value matched neither
     * type; {@code Discord2FA} then opens no storage at all and every pre-login applies {@code on-storage-failure}
     * (fail closed), instead of opening an empty data.yml in which every MySQL-linked player would look unlinked.
     */
    public enum StorageType {
        YAML, MYSQL, INVALID
    }

    /**
     * {@code bot.*}.
     *
     * @param token           bot token (never log it)
     * @param activityEnabled {@code bot-activity.enabled}
     * @param activityType    {@code bot-activity.type}, upper case
     * @param activityText    {@code bot-activity.text}
     * @param dmIntervalMillis {@code bot-dm-pacing.interval-millis}: minimum time between two DM starts, 100..5000
     *                         (default 250; clamped by {@code load}; added by I for B.md request 2)
     * @param dmMaxInFlight    {@code bot-dm-pacing.max-in-flight}: DMs in flight at once, 1..10 (default 3)
     * @param proxy            {@code bot-proxy.*} (spec A3.8): outbound proxy for REST and gateway; default none
     */
    public static final class Bot {
        /** Default of {@code bot-dm-pacing.interval-millis}. */
        public static final int DEFAULT_DM_INTERVAL_MILLIS = 250;
        /** Default of {@code bot-dm-pacing.max-in-flight}. */
        public static final int DEFAULT_DM_MAX_IN_FLIGHT = 3;

        private final String token;
        private final boolean activityEnabled;
        private final String activityType;
        private final String activityText;
        private final int dmIntervalMillis;
        private final int dmMaxInFlight;
        private final BotProxy proxy;

        /** Bot settings with the default DM pacing. */
        public Bot(String token, boolean activityEnabled, String activityType, String activityText) {
            this(token, activityEnabled, activityType, activityText, DEFAULT_DM_INTERVAL_MILLIS,
                    DEFAULT_DM_MAX_IN_FLIGHT);
        }

        /** Bot settings without an outbound proxy. */
        public Bot(String token, boolean activityEnabled, String activityType, String activityText,
                   int dmIntervalMillis, int dmMaxInFlight) {
            this(token, activityEnabled, activityType, activityText, dmIntervalMillis, dmMaxInFlight, null);
        }

        public Bot(String token, boolean activityEnabled, String activityType, String activityText,
                   int dmIntervalMillis, int dmMaxInFlight, BotProxy proxy) {
            token = token == null ? "" : token.trim();
            proxy = proxy == null ? BotProxy.NONE : proxy;
            activityType = activityType == null ? "PLAYING" : activityType.trim().toUpperCase(Locale.ROOT);
            activityText = activityText == null ? "" : activityText;

            this.token = token;
            this.activityEnabled = activityEnabled;
            this.activityType = activityType;
            this.activityText = activityText;
            this.dmIntervalMillis = dmIntervalMillis;
            this.dmMaxInFlight = dmMaxInFlight;
            this.proxy = proxy;
        }

        /** @return the outbound proxy settings ({@link BotProxy#NONE} when not configured) */
        public BotProxy proxy() {
            return proxy;
        }

        public String token() {
            return token;
        }

        public boolean activityEnabled() {
            return activityEnabled;
        }

        public String activityType() {
            return activityType;
        }

        public String activityText() {
            return activityText;
        }

        public int dmIntervalMillis() {
            return dmIntervalMillis;
        }

        public int dmMaxInFlight() {
            return dmMaxInFlight;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Bot)) {
                return false;
            }
            Bot that = (Bot) o;
            return Objects.equals(token, that.token)
                    && activityEnabled == that.activityEnabled
                    && Objects.equals(activityType, that.activityType)
                    && Objects.equals(activityText, that.activityText)
                    && dmIntervalMillis == that.dmIntervalMillis
                    && dmMaxInFlight == that.dmMaxInFlight
                    && Objects.equals(proxy, that.proxy);
        }

        @Override
        public int hashCode() {
            return Objects.hash(token, activityEnabled, activityType, activityText, dmIntervalMillis, dmMaxInFlight, proxy);
        }

        /** @return true if a token other than the shipped placeholder is set */
        public boolean tokenConfigured() {
            return !token.isEmpty() && !token.equalsIgnoreCase(TOKEN_PLACEHOLDER)
                    && !token.equalsIgnoreCase(OLD_TOKEN_PLACEHOLDER);
        }

        @Override
        public String toString() {
            return "Bot{token=<hidden>, activityEnabled=" + activityEnabled + ", activityType=" + activityType
                    + ", dmIntervalMillis=" + dmIntervalMillis + ", dmMaxInFlight=" + dmMaxInFlight + ", proxy=" + proxy + '}';
        }

    }

    /** {@code bot-proxy.type} (spec A3.8). */
    public enum ProxyType {
        /** Direct connection (default). */
        NONE,
        /** HTTP proxy with CONNECT (REST and gateway; host names are resolved by the proxy). */
        HTTP,
        /** SOCKS5 proxy (host names are resolved by the proxy: works where local DNS is poisoned). */
        SOCKS5
    }

    /**
     * {@code bot-proxy.*} (spec A3.8). Values are stored as given ({@code load} validates them); the password is
     * never part of {@link #toString()}.
     *
     * @param type     NONE / HTTP / SOCKS5
     * @param host     proxy host (empty with NONE)
     * @param port     proxy port 1..65535 (validated by {@code load})
     * @param username user name, empty = no authentication
     * @param password password (never log it)
     */
    public static final class BotProxy {
        /** No proxy. */
        public static final BotProxy NONE = new BotProxy(ProxyType.NONE, "", 1080, "", "");

        private final ProxyType type;
        private final String host;
        private final int port;
        private final String username;
        private final String password;

        public BotProxy(ProxyType type, String host, int port, String username, String password) {
            this.type = type == null ? ProxyType.NONE : type;
            this.host = host == null ? "" : host;
            this.port = port;
            this.username = username == null ? "" : username;
            this.password = password == null ? "" : password;
        }

        public ProxyType type() {
            return type;
        }

        public String host() {
            return host;
        }

        public int port() {
            return port;
        }

        public String username() {
            return username;
        }

        public String password() {
            return password;
        }

        /** @return true when a proxy is configured (type other than NONE) */
        public boolean enabled() {
            return type != ProxyType.NONE;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof BotProxy)) {
                return false;
            }
            BotProxy that = (BotProxy) o;
            return type == that.type && port == that.port && host.equals(that.host)
                    && username.equals(that.username) && password.equals(that.password);
        }

        @Override
        public int hashCode() {
            return Objects.hash(type, host, port, username, password);
        }

        @Override
        public String toString() {
            return "BotProxy[type=" + type + ", host=" + host + ", port=" + port + ", auth="
                    + (username.isEmpty() ? "none" : "<hidden>") + "]";
        }
    }

    /**
     * {@code verification.*}.
     *
     * @param mode                 BUTTON / CODE / BOTH
     * @param timeoutSeconds       10..600 (default 60)
     * @param maxAttempts          1..20 (default 5)
     * @param attemptWindowMinutes 1..1440 (default 30)
     * @param onFailCommands       console commands with {@code %player%}
     * @param onDenyCommands       {@code denied-console-commands} (spec A3.7): console commands run when the
     *                             linked Discord user presses Deny ("not me"), with {@code %player%} and
     *                             {@code %ip%} (clear-text IP of the denied connection, checked to be an address
     *                             before it is inserted); default empty
     */
    public static final class Verification {
        private final Mode mode;
        private final int timeoutSeconds;
        private final int maxAttempts;
        private final int attemptWindowMinutes;
        private final List<String> onFailCommands;
        private final List<String> onDenyCommands;

        /** Verification settings without deny commands. */
        public Verification(Mode mode, int timeoutSeconds, int maxAttempts, int attemptWindowMinutes, List<String> onFailCommands) {
            this(mode, timeoutSeconds, maxAttempts, attemptWindowMinutes, onFailCommands, null);
        }

        public Verification(Mode mode, int timeoutSeconds, int maxAttempts, int attemptWindowMinutes, List<String> onFailCommands,
                            List<String> onDenyCommands) {
            Objects.requireNonNull(mode, "mode");
            onFailCommands = onFailCommands == null ? Java8.listOf() : Java8.listCopyOf(onFailCommands);
            onDenyCommands = onDenyCommands == null ? Java8.listOf() : Java8.listCopyOf(onDenyCommands);

            this.mode = mode;
            this.timeoutSeconds = timeoutSeconds;
            this.maxAttempts = maxAttempts;
            this.attemptWindowMinutes = attemptWindowMinutes;
            this.onFailCommands = onFailCommands;
            this.onDenyCommands = onDenyCommands;
        }

        public List<String> onDenyCommands() {
            return onDenyCommands;
        }

        public Mode mode() {
            return mode;
        }

        public int timeoutSeconds() {
            return timeoutSeconds;
        }

        public int maxAttempts() {
            return maxAttempts;
        }

        public int attemptWindowMinutes() {
            return attemptWindowMinutes;
        }

        public List<String> onFailCommands() {
            return onFailCommands;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Verification)) {
                return false;
            }
            Verification that = (Verification) o;
            return Objects.equals(mode, that.mode)
                    && timeoutSeconds == that.timeoutSeconds
                    && maxAttempts == that.maxAttempts
                    && attemptWindowMinutes == that.attemptWindowMinutes
                    && Objects.equals(onFailCommands, that.onFailCommands)
                    && Objects.equals(onDenyCommands, that.onDenyCommands);
        }

        @Override
        public int hashCode() {
            return Objects.hash(mode, timeoutSeconds, maxAttempts, attemptWindowMinutes, onFailCommands, onDenyCommands);
        }

        @Override
        public String toString() {
            return "Verification[mode=" + mode + ", timeoutSeconds=" + timeoutSeconds + ", maxAttempts=" + maxAttempts + ", attemptWindowMinutes=" + attemptWindowMinutes + ", onFailCommands=" + onFailCommands + ", onDenyCommands=" + onDenyCommands + "]";
        }

        /** @return the timeout as a duration */
        public Duration timeout() {
            return Duration.ofSeconds(timeoutSeconds);
        }

        /** @return the attempt window as a duration */
        public Duration attemptWindow() {
            return Duration.ofMinutes(attemptWindowMinutes);
        }

    }

    /**
     * {@code trusted-ip.*}.
     *
     * @param enabled on/off
     * @param hours   1..8760 (default 24)
     */
    public static final class TrustedIp {
        private final boolean enabled;
        private final int hours;

        public TrustedIp(boolean enabled, int hours) {
            this.enabled = enabled;
            this.hours = hours;
        }

        public boolean enabled() {
            return enabled;
        }

        public int hours() {
            return hours;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof TrustedIp)) {
                return false;
            }
            TrustedIp that = (TrustedIp) o;
            return enabled == that.enabled
                    && hours == that.hours;
        }

        @Override
        public int hashCode() {
            return Objects.hash(enabled, hours);
        }

        @Override
        public String toString() {
            return "TrustedIp[enabled=" + enabled + ", hours=" + hours + "]";
        }

        /** @return trust duration */
        public Duration duration() {
            return Duration.ofHours(hours);
        }

    }

    /**
     * {@code linking.*}.
     *
     * @param selfService       {@code authentication-for-players.enabled}
     * @param codeExpiryMinutes 1..60 (default 5)
     */
    public static final class Linking {
        private final boolean selfService;
        private final int codeExpiryMinutes;
        private final int adminCodeExpiryHours;

        public Linking(boolean selfService, int codeExpiryMinutes) {
            this(selfService, codeExpiryMinutes, 24);
        }

        /**
         * @param adminCodeExpiryHours A5.2.1 {@code admin-link-code-expiry-hours}: lifetime of an administrator's link
         *                             code (1 - 168, default 24)
         */
        public Linking(boolean selfService, int codeExpiryMinutes, int adminCodeExpiryHours) {
            this.selfService = selfService;
            this.codeExpiryMinutes = codeExpiryMinutes;
            this.adminCodeExpiryHours = adminCodeExpiryHours;
        }

        /** @return {@code admin-link-code-expiry-hours} */
        public int adminCodeExpiryHours() {
            return adminCodeExpiryHours;
        }

        /** @return lifetime of an administrator's link code */
        public Duration adminCodeExpiry() {
            return Duration.ofHours(adminCodeExpiryHours);
        }

        public boolean selfService() {
            return selfService;
        }

        public int codeExpiryMinutes() {
            return codeExpiryMinutes;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Linking)) {
                return false;
            }
            Linking that = (Linking) o;
            return selfService == that.selfService
                    && codeExpiryMinutes == that.codeExpiryMinutes
                    && adminCodeExpiryHours == that.adminCodeExpiryHours;
        }

        @Override
        public int hashCode() {
            return Objects.hash(selfService, codeExpiryMinutes, adminCodeExpiryHours);
        }

        @Override
        public String toString() {
            return "Linking[selfService=" + selfService + ", codeExpiryMinutes=" + codeExpiryMinutes
                    + ", adminCodeExpiryHours=" + adminCodeExpiryHours + "]";
        }

        /** @return link code TTL */
        public Duration codeExpiry() {
            return Duration.ofMinutes(codeExpiryMinutes);
        }

    }

    /**
     * {@code notifications.*} (spec 5.7).
     *
     * @param adminIds          valid Discord ids only (invalid entries dropped by {@code load} with a warning)
     * @param channelId         channel id, or empty
     * @param verified          report successful verifications
     * @param wrongCode         report wrong codes
     * @param attemptsExhausted report exhausted attempts
     * @param denied            report denied logins
     */
    public static final class Notifications {
        private final List<String> adminIds;
        private final String channelId;
        private final boolean verified;
        private final boolean wrongCode;
        private final boolean attemptsExhausted;
        private final boolean denied;

        public Notifications(List<String> adminIds, String channelId, boolean verified, boolean wrongCode, boolean attemptsExhausted, boolean denied) {
            adminIds = adminIds == null ? Java8.listOf() : Java8.listCopyOf(adminIds);
            channelId = channelId == null ? "" : channelId.trim();

            this.adminIds = adminIds;
            this.channelId = channelId;
            this.verified = verified;
            this.wrongCode = wrongCode;
            this.attemptsExhausted = attemptsExhausted;
            this.denied = denied;
        }

        public List<String> adminIds() {
            return adminIds;
        }

        public String channelId() {
            return channelId;
        }

        public boolean verified() {
            return verified;
        }

        public boolean wrongCode() {
            return wrongCode;
        }

        public boolean attemptsExhausted() {
            return attemptsExhausted;
        }

        public boolean denied() {
            return denied;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Notifications)) {
                return false;
            }
            Notifications that = (Notifications) o;
            return Objects.equals(adminIds, that.adminIds)
                    && Objects.equals(channelId, that.channelId)
                    && verified == that.verified
                    && wrongCode == that.wrongCode
                    && attemptsExhausted == that.attemptsExhausted
                    && denied == that.denied;
        }

        @Override
        public int hashCode() {
            return Objects.hash(adminIds, channelId, verified, wrongCode, attemptsExhausted, denied);
        }

        @Override
        public String toString() {
            return "Notifications[adminIds=" + adminIds + ", channelId=" + channelId + ", verified=" + verified + ", wrongCode=" + wrongCode + ", attemptsExhausted=" + attemptsExhausted + ", denied=" + denied + "]";
        }

        /** @return true if there is at least one recipient */
        public boolean hasRecipients() {
            return !adminIds.isEmpty() || !channelId.isEmpty();
        }

    }

    /**
     * {@code storage.*}.
     *
     * @param type               YAML / MYSQL
     * @param loadTimeoutSeconds bounded wait at pre-login, 1..30 (default 5)
     * @param mysql              MySQL settings (used only for MYSQL and for the v3 MySQL import)
     */
    public static final class StorageSettings {
        private final StorageType type;
        private final int loadTimeoutSeconds;
        private final MySql mysql;

        public StorageSettings(StorageType type, int loadTimeoutSeconds, MySql mysql) {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(mysql, "mysql");

            this.type = type;
            this.loadTimeoutSeconds = loadTimeoutSeconds;
            this.mysql = mysql;
        }

        public StorageType type() {
            return type;
        }

        public int loadTimeoutSeconds() {
            return loadTimeoutSeconds;
        }

        public MySql mysql() {
            return mysql;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof StorageSettings)) {
                return false;
            }
            StorageSettings that = (StorageSettings) o;
            return Objects.equals(type, that.type)
                    && loadTimeoutSeconds == that.loadTimeoutSeconds
                    && Objects.equals(mysql, that.mysql);
        }

        @Override
        public int hashCode() {
            return Objects.hash(type, loadTimeoutSeconds, mysql);
        }

        @Override
        public String toString() {
            return "StorageSettings[type=" + type + ", loadTimeoutSeconds=" + loadTimeoutSeconds + ", mysql=" + mysql + "]";
        }

        /** @return the pre-login wait */
        public Duration loadTimeout() {
            return Duration.ofSeconds(loadTimeoutSeconds);
        }

    }

    /**
     * {@code mysql.*}. The table prefix is fixed to {@code d2fa_} (spec 4).
     *
     * @param host     host
     * @param port     port
     * @param database database name
     * @param username user
     * @param password password (never log it)
     * @param useSsl   {@code use-ssl}
     * @param poolSize Hikari maximum pool size, 1..20 (default 4)
     */
    public static final class MySql {
        private final String host;
        private final int port;
        private final String database;
        private final String username;
        private final String password;
        private final boolean useSsl;
        private final int poolSize;

        public MySql(String host, int port, String database, String username, String password, boolean useSsl, int poolSize) {
            host = host == null ? "localhost" : host;
            database = database == null ? "" : database;
            username = username == null ? "" : username;
            password = password == null ? "" : password;

            this.host = host;
            this.port = port;
            this.database = database;
            this.username = username;
            this.password = password;
            this.useSsl = useSsl;
            this.poolSize = poolSize;
        }

        public String host() {
            return host;
        }

        public int port() {
            return port;
        }

        public String database() {
            return database;
        }

        public String username() {
            return username;
        }

        public String password() {
            return password;
        }

        public boolean useSsl() {
            return useSsl;
        }

        public int poolSize() {
            return poolSize;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof MySql)) {
                return false;
            }
            MySql that = (MySql) o;
            return Objects.equals(host, that.host)
                    && port == that.port
                    && Objects.equals(database, that.database)
                    && Objects.equals(username, that.username)
                    && Objects.equals(password, that.password)
                    && useSsl == that.useSsl
                    && poolSize == that.poolSize;
        }

        @Override
        public int hashCode() {
            return Objects.hash(host, port, database, username, password, useSsl, poolSize);
        }

        @Override
        public String toString() {
            return "MySql{" + username + "@" + host + ":" + port + "/" + database + ", ssl=" + useSsl + '}';
        }

    }

    /**
     * The defaults of the bundled {@code config.yml}. Used by tests of other packages and as fallback values by
     * {@link #load}.
     *
     * @return default settings
     */
    public static Settings defaults() {
        // the v3 values of the bundled file (A4 item 5); v4-only keys at their documented defaults
        return new Settings(
                LANGUAGE,
                "My Minecraft Server",
                new Bot(TOKEN_PLACEHOLDER, false, "PLAYING", "Minecraft"),
                new Verification(Mode.BOTH, 60, 5, 30, Java8.listOf(), Java8.listOf()),
                6,
                new TrustedIp(true, 24),
                FailurePolicy.DENY,
                FailurePolicy.DENY,
                new Linking(false, 5, 24),
                true,
                false,
                new Notifications(Java8.listOf(), "", true, true, true, true),
                new StorageSettings(StorageType.YAML, 5,
                        new MySql("localhost", 3306, "minecraft", "root", "1234", false, 4)),
                Java8.listOf("auth"),
                HoldStyle.SIT,
                true,
                true,
                "",
                BedrockPolicy.STAFF_ONLY,
                false,
                CodeType.NUMERIC,
                true,
                new Whitelists(null, null, null, null, null, Java8.listOf("PHYSICAL"), null));
    }

    /**
     * Parses a loaded {@code config.yml} (after {@link ConfigMigrator} ran). Invalid values are replaced by the
     * default with one warning each; never throws for bad user input. Package D implements this.
     *
     * @param config the configuration root
     * @param logger plugin logger for warnings
     * @return the snapshot
     */
    public static Settings load(ConfigurationSection config, java.util.logging.Logger logger) {
        // package D: typed parsing with one warning per invalid value lives in SettingsLoader
        return SettingsLoader.load(config, logger);
    }
}

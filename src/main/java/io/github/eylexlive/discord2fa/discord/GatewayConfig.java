package io.github.eylexlive.discord2fa.discord;

import java.time.Duration;
import java.util.Objects;

/**
 * Start-up configuration of the gateway. Built by {@code Discord2FA} from {@code Settings} and {@code Messages}
 * so the gateway stays free of Bukkit and config classes. Immutable for the gateway's lifetime: changing the
 * token or activity takes effect only after a restart of the gateway (package I decides whether
 * {@code /discord2fa reload} restarts it).
 *
 * @param botToken                 bot token (never logged; {@link #toString()} hides it)
 * @param activityEnabled          show an activity
 * @param activityType             JDA 6 {@code Activity.ActivityType} name: PLAYING, STREAMING, LISTENING,
 *                                 WATCHING, CUSTOM_STATUS, COMPETING (invalid → PLAYING with a warning)
 * @param activityText             activity text
 * @param linkCommandDescription   description of the {@code /link} slash command (1..100 chars)
 * @param linkOptionDescription    description of its {@code code} option (1..100 chars)
 * @param buttonErrorText          ephemeral reply when {@link GatewayListener#onButton} throws (Integration passes
 *                                 {@code messages.plain(discord.button-error)})
 * @param linkErrorText            deferred reply when {@link GatewayListener#onLinkCommand} fails (Integration
 *                                 passes {@code messages.plain(discord.link-error)})
 * @param requestInvalidText       ephemeral reply when a tracked request is clicked by someone other than its
 *                                 recipient (spec 5.3.7; Integration passes {@code messages.plain(discord.request-invalid)};
 *                                 added by I for B.md request 1; the 9-argument constructor uses
 *                                 {@code buttonErrorText} here)
 * @param shutdownTimeout          bounded wait for {@link DiscordGateway#stop()}
 * @param dmIntervalMillis         minimum time between two DM starts ({@code bot-dm-pacing.interval-millis}; values
 *                                 below 1 use {@link #DEFAULT_DM_INTERVAL_MILLIS}; B.md request 2)
 * @param dmMaxInFlight            DMs in flight at once ({@code bot-dm-pacing.max-in-flight}; values below 1 use
 *                                 {@link #DEFAULT_DM_MAX_IN_FLIGHT})
 * @param proxy                    outbound proxy for REST and gateway ({@code bot-proxy.*}, spec A3.8, hardening;
 *                                 the older constructors use {@link ProxyConfig#NONE})
 */
public final class GatewayConfig {
    private final String botToken;
    private final boolean activityEnabled;
    private final String activityType;
    private final String activityText;
    private final String linkCommandDescription;
    private final String linkOptionDescription;
    private final String buttonErrorText;
    private final String linkErrorText;
    private final String requestInvalidText;
    private final Duration shutdownTimeout;
    private final long dmIntervalMillis;
    private final int dmMaxInFlight;
    private final ProxyConfig proxy;

    /** Default minimum time between two DM starts. */
    public static final long DEFAULT_DM_INTERVAL_MILLIS = 250L;
    /** Default number of DMs in flight. */
    public static final int DEFAULT_DM_MAX_IN_FLIGHT = 3;

    public GatewayConfig(String botToken, boolean activityEnabled, String activityType, String activityText, String linkCommandDescription, String linkOptionDescription, String buttonErrorText, String linkErrorText, Duration shutdownTimeout) {
        this(botToken, activityEnabled, activityType, activityText, linkCommandDescription, linkOptionDescription,
                buttonErrorText, linkErrorText, buttonErrorText, shutdownTimeout);
    }

    public GatewayConfig(String botToken, boolean activityEnabled, String activityType, String activityText, String linkCommandDescription, String linkOptionDescription, String buttonErrorText, String linkErrorText, String requestInvalidText, Duration shutdownTimeout) {
        this(botToken, activityEnabled, activityType, activityText, linkCommandDescription, linkOptionDescription,
                buttonErrorText, linkErrorText, requestInvalidText, shutdownTimeout, DEFAULT_DM_INTERVAL_MILLIS,
                DEFAULT_DM_MAX_IN_FLIGHT);
    }

    public GatewayConfig(String botToken, boolean activityEnabled, String activityType, String activityText, String linkCommandDescription, String linkOptionDescription, String buttonErrorText, String linkErrorText, String requestInvalidText, Duration shutdownTimeout, long dmIntervalMillis, int dmMaxInFlight) {
        this(botToken, activityEnabled, activityType, activityText, linkCommandDescription, linkOptionDescription,
                buttonErrorText, linkErrorText, requestInvalidText, shutdownTimeout, dmIntervalMillis, dmMaxInFlight,
                ProxyConfig.NONE);
    }

    public GatewayConfig(String botToken, boolean activityEnabled, String activityType, String activityText, String linkCommandDescription, String linkOptionDescription, String buttonErrorText, String linkErrorText, String requestInvalidText, Duration shutdownTimeout, long dmIntervalMillis, int dmMaxInFlight, ProxyConfig proxy) {
        Objects.requireNonNull(botToken, "botToken");
        activityType = activityType == null ? "PLAYING" : activityType;
        activityText = activityText == null ? "" : activityText;
        Objects.requireNonNull(linkCommandDescription, "linkCommandDescription");
        Objects.requireNonNull(linkOptionDescription, "linkOptionDescription");
        Objects.requireNonNull(buttonErrorText, "buttonErrorText");
        Objects.requireNonNull(linkErrorText, "linkErrorText");
        Objects.requireNonNull(requestInvalidText, "requestInvalidText");
        shutdownTimeout = shutdownTimeout == null ? Duration.ofSeconds(5) : shutdownTimeout;

        this.botToken = botToken;
        this.activityEnabled = activityEnabled;
        this.activityType = activityType;
        this.activityText = activityText;
        this.linkCommandDescription = linkCommandDescription;
        this.linkOptionDescription = linkOptionDescription;
        this.buttonErrorText = buttonErrorText;
        this.linkErrorText = linkErrorText;
        this.requestInvalidText = requestInvalidText;
        this.shutdownTimeout = shutdownTimeout;
        this.dmIntervalMillis = dmIntervalMillis < 1L ? DEFAULT_DM_INTERVAL_MILLIS : dmIntervalMillis;
        this.dmMaxInFlight = dmMaxInFlight < 1 ? DEFAULT_DM_MAX_IN_FLIGHT : dmMaxInFlight;
        this.proxy = proxy == null ? ProxyConfig.NONE : proxy;
    }

    /** @return the outbound proxy ({@link ProxyConfig#NONE} for a direct connection) */
    public ProxyConfig proxy() {
        return proxy;
    }

    public String botToken() {
        return botToken;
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

    public String linkCommandDescription() {
        return linkCommandDescription;
    }

    public String linkOptionDescription() {
        return linkOptionDescription;
    }

    public String buttonErrorText() {
        return buttonErrorText;
    }

    public String linkErrorText() {
        return linkErrorText;
    }

    public String requestInvalidText() {
        return requestInvalidText;
    }

    public Duration shutdownTimeout() {
        return shutdownTimeout;
    }

    public long dmIntervalMillis() {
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
        if (!(o instanceof GatewayConfig)) {
            return false;
        }
        GatewayConfig that = (GatewayConfig) o;
        return Objects.equals(botToken, that.botToken)
                && activityEnabled == that.activityEnabled
                && Objects.equals(activityType, that.activityType)
                && Objects.equals(activityText, that.activityText)
                && Objects.equals(linkCommandDescription, that.linkCommandDescription)
                && Objects.equals(linkOptionDescription, that.linkOptionDescription)
                && Objects.equals(buttonErrorText, that.buttonErrorText)
                && Objects.equals(linkErrorText, that.linkErrorText)
                && Objects.equals(requestInvalidText, that.requestInvalidText)
                && Objects.equals(shutdownTimeout, that.shutdownTimeout)
                && dmIntervalMillis == that.dmIntervalMillis
                && dmMaxInFlight == that.dmMaxInFlight
                && Objects.equals(proxy, that.proxy);
    }

    @Override
    public int hashCode() {
        return Objects.hash(botToken, activityEnabled, activityType, activityText, linkCommandDescription, linkOptionDescription, buttonErrorText, linkErrorText, requestInvalidText, shutdownTimeout, dmIntervalMillis, dmMaxInFlight, proxy);
    }

    /** Name of the slash command (spec 5.5). */
    public static final String LINK_COMMAND = "link";
    /** Name of its single required string option. */
    public static final String LINK_OPTION = "code";


    @Override
    public String toString() {
        return "GatewayConfig{token=<hidden>, activityEnabled=" + activityEnabled + ", activityType=" + activityType + ", proxy=" + proxy + '}';
    }
}

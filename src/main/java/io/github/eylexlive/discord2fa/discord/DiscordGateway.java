package io.github.eylexlive.discord2fa.discord;

import java.util.Collection;
import java.util.concurrent.CompletableFuture;

/**
 * Everything the plugin needs from Discord. Implemented by {@link JdaGateway} (package B); tests use fakes.
 * Signatures use neither Bukkit nor JDA types, so the gateway can run standalone from the shaded jar and other
 * packages can be tested without a bot.
 *
 * <h2>Texts</h2>
 * The gateway never chooses wording. Every text is rendered by the caller from the texts in {@code config.yml}
 * ({@code v4-messages.discord.*} and the v3 Discord texts, plain Discord markdown, no {@code &} colour codes) and
 * passed in.
 *
 * <h2>Futures</h2>
 * Every returned future <b>completes normally</b>: failures are mapped to {@link DeliveryResult} /
 * {@link UserLookup.Status} and logged once by the gateway with the reason (never with the token or a code).
 * Futures complete on JDA threads (or immediately on the caller thread when the bot is unavailable or the id
 * is invalid). They report the real outcome of the REST call: {@link DeliveryResult#SENT} only after Discord
 * accepted the message (v3 defect 5).
 *
 * <h2>Rules for the implementation (spec 2, 2b)</h2>
 * <ul>
 *   <li>Zero gateway intents ({@code JDABuilder.createLight(token, EnumSet.noneOf(GatewayIntent.class))}).</li>
 *   <li>Never {@code jda.getUserById} (no cache); use {@code retrieveUserById}. A non-numeric id throws
 *       {@code NumberFormatException} synchronously: validate with {@code DiscordIds} first and map to
 *       {@link DeliveryResult#UNKNOWN_USER} / {@link UserLookup.Status#INVALID_ID}.</li>
 *   <li>Register {@code /link} with {@code jda.upsertCommand(...)} only. <b>Never call
 *       {@code updateCommands()}</b> (it replaces the bot's whole global command list; spec 2b overrides the
 *       contrary sentence in 5.5).</li>
 *   <li>Acknowledge every interaction first ({@code deferEdit()} for buttons, {@code deferReply(true)} for
 *       {@code /link}), then call the {@link GatewayListener}, then edit / reply through the hook.</li>
 *   <li>Ignore buttons whose id does not parse with {@link ButtonIds#parse}.</li>
 * </ul>
 */
public interface DiscordGateway {

    /**
     * Sets the callback target. Must be called before {@link #start()}; calling it later replaces the listener.
     *
     * @param listener the listener (AuthService)
     */
    void setListener(GatewayListener listener);

    /**
     * Logs in asynchronously (never blocks the caller), sets the activity, registers {@code /link} with
     * {@code upsertCommand}.
     *
     * @return completes when the bot is CONNECTED and ready, or exceptionally if the token is missing/invalid or
     * login failed (the plugin keeps running; {@link #isReady()} stays false and {@code on-bot-unavailable}
     * applies)
     */
    CompletableFuture<Void> start();

    /**
     * Shuts JDA down, waiting at most {@link GatewayConfig#shutdownTimeout()} (then {@code shutdownNow}).
     * Blocking but bounded; called on the server thread during disable. Idempotent.
     */
    void stop();

    /**
     * @return true if a JDA instance exists and its status is CONNECTED (spec 5.4). Cheap, thread-safe.
     */
    boolean isReady();

    /**
     * BUTTON / BOTH mode (spec 5.3.2): DMs {@code text} with an Approve button
     * ({@link ButtonIds#approve(String)}) and a Deny button ({@link ButtonIds#deny(String)}). For BOTH mode the
     * caller puts the code into {@code text}. On success the gateway remembers the message for
     * {@link #resolveRequest}.
     *
     * @param discordId    recipient (linked Discord id)
     * @param sessionId    session id for the component ids
     * @param text         rendered message
     * @param approveLabel rendered label of the approve button (1..80 chars)
     * @param denyLabel    rendered label of the deny button (1..80 chars)
     * @return the delivery result
     */
    CompletableFuture<DeliveryResult> sendApprovalRequest(String discordId, String sessionId, String text,
                                                          String approveLabel, String denyLabel);

    /**
     * CODE mode (spec 5.3.2): DMs {@code text} (which contains the code) without buttons. On success the gateway
     * remembers the message for {@link #resolveRequest}.
     *
     * @param discordId recipient
     * @param sessionId session id (used only as the key for {@link #resolveRequest})
     * @param text      rendered message including the code
     * @return the delivery result
     */
    CompletableFuture<DeliveryResult> sendCode(String discordId, String sessionId, String text);

    /**
     * Plain DM without tracking (e.g. "your account is now linked", unlink confirmation result).
     *
     * @param discordId recipient
     * @param text      rendered message
     * @return the delivery result
     */
    CompletableFuture<DeliveryResult> sendDirectMessage(String discordId, String text);

    /**
     * Admin notifications (spec 5.7): DM each id in {@code adminIds} and post to {@code channelId} if not blank.
     * Invalid ids are skipped with a warning. Each failure is logged with its {@link DeliveryResult}.
     *
     * @param adminIds  Discord ids from {@code logs.admin-ids} (may be empty)
     * @param channelId text channel id from {@code logs-channel-id} (blank = none)
     * @param text      rendered message
     * @return completes when every send has finished (never exceptionally)
     */
    CompletableFuture<Void> notifyAdmins(Collection<String> adminIds, String channelId, String text);

    /**
     * Ends the DM sent for a session that finished in another way (code, backup code, timeout, quit, admin
     * release): replaces its content with {@code finalText} and removes the buttons, then forgets it.
     * <ul>
     *   <li>Tracked message → edit now, then forget.</li>
     *   <li>A {@link #sendApprovalRequest} / {@link #sendCode} for {@code sessionId} still in flight → remember
     *       {@code finalText} (tombstone with a TTL, e.g. 10 minutes) and apply it as soon as that send succeeds,
     *       instead of tracking the new message; so a player who quits or times out before the DM is delivered
     *       never leaves live buttons behind.</li>
     *   <li>Nothing tracked or in flight (already resolved by an accepted click, or delivery failed) → no-op.</li>
     * </ul>
     * Tracking is forgotten only after an accepted click or this call; a rejected click keeps it. Safe to call
     * more than once.
     *
     * @param sessionId session id
     * @param finalText rendered replacement text
     * @return completes when the edit finished or was skipped (never exceptionally)
     */
    CompletableFuture<Void> resolveRequest(String sessionId, String finalText);

    /**
     * Fallback when the approval DM cannot be delivered (spec A3.3, {@code fallback-channel-id}): posts
     * {@code text} to a text channel, mentioning {@code discordId} (only that user is pinged; no other mention is
     * parsed), with the same Approve / Deny buttons as {@link #sendApprovalRequest}. Classic message (content plus
     * one action row), never Components V2. The message is tracked for {@link #resolveRequest} like a DM, with
     * {@code discordId} as the only user whose clicks reach the listener (others get the "request invalid" text,
     * and {@code AuthSession} checks the clicker again). The caller never puts a code into {@code text}.
     *
     * @param channelId    text channel id (validated)
     * @param discordId    the linked Discord user (mentioned, the only allowed clicker)
     * @param sessionId    session id for the component ids
     * @param text         rendered message without any code
     * @param approveLabel approve label
     * @param denyLabel    deny label
     * @return the delivery result; the default implementation (gateways without channel support) answers ERROR
     */
    default CompletableFuture<DeliveryResult> sendApprovalToChannel(String channelId, String discordId,
                                                                    String sessionId, String text,
                                                                    String approveLabel, String denyLabel) {
        return CompletableFuture.completedFuture(DeliveryResult.ERROR);
    }

    /**
     * Bot status for {@code /discord2fa setup} (spec A3.6). Cheap, thread-safe, never blocks.
     *
     * @return the status; the default implementation knows only {@link #isReady()}
     */
    default GatewayStatus status() {
        return new GatewayStatus(isReady() ? GatewayStatus.State.ONLINE : GatewayStatus.State.OFFLINE, "", "",
                GatewayStatus.CommandState.NOT_STARTED);
    }

    /**
     * Confirms that a Discord user exists ({@code retrieveUserById}) for {@code /discord2fa add}.
     *
     * @param discordId candidate id (validated with {@code DiscordIds} first)
     * @return the lookup result
     */
    CompletableFuture<UserLookup> lookupUser(String discordId);

    /**
     * A7.1: members whose username or server nickname starts with {@code query}, in every server the bot is in
     * (REST {@code GET /users/@me/guilds}, cached a few minutes, then {@code GET /guilds/{id}/members/search} per
     * server; no gateway intent, no member cache). Rate limiting is JDA's. Never completes exceptionally.
     *
     * @param query the prefix (the caller validates length and characters)
     * @param limit maximum members per server (1..100)
     * @return the raw result; the default (gateways without search) is {@link MemberSearch.Status#ERROR}
     */
    default CompletableFuture<MemberSearch> searchMembers(String query, int limit) {
        return CompletableFuture.completedFuture(MemberSearch.of(MemberSearch.Status.ERROR, "not supported"));
    }

    /**
     * Coordinator addition to A7.1.4: the DM an administrator's link sends to the Discord account (instead of the bare
     * test DM): {@code text} with ONE button labelled {@code buttonLabel} whose custom id is {@code customId}
     * ({@link ButtonIds#notMe}). The message is not tracked (the button is stateless: the listener decides from the
     * id and the stored link, {@link GatewayListener#onNotMe}). {@code buttonLabel} null = no button.
     *
     * @return the delivery result; the default sends a plain DM
     */
    default CompletableFuture<DeliveryResult> sendLinkNotice(String discordId, String text, String customId,
                                                             String buttonLabel) {
        return sendDirectMessage(discordId, text);
    }
}

package io.github.eylexlive.discord2fa.discord;

import java.util.concurrent.CompletableFuture;

/**
 * Callbacks from the Discord gateway into the plugin. Implemented by {@code auth.AuthService} (package C);
 * registered with {@link DiscordGateway#setListener(GatewayListener)} before {@link DiscordGateway#start()}.
 * No Bukkit or JDA imports (texts are already rendered by the listener).
 *
 * <h2>Threading</h2>
 * Both methods are called on a JDA thread. Implementations must not touch Bukkit there: they decide using
 * thread-safe state ({@code SessionRegistry}, {@code AuthSession}, {@code LinkRequests}) and hop to the server
 * thread with {@code Scheduler.runSync} for player effects. They must not block.
 */
public interface GatewayListener {

    /**
     * A button with one of our ids ({@link ButtonIds#parse}) was clicked. The gateway has ALREADY acknowledged the
     * interaction with {@code deferEdit()} (Discord's 3-second rule) before calling this.
     *
     * <p>The decision is synchronous: look up the session by id, check that {@code clickerDiscordId} equals the
     * session's Discord id and resolve the session atomically. Side effects on the player are scheduled, not
     * awaited.
     *
     * @param action           approve or deny
     * @param sessionId        session id from the component id
     * @param clickerDiscordId Discord id of the user who clicked
     * @return what to do with the message; never null. If this method throws, the gateway logs it and replies
     * ephemerally with {@link GatewayConfig#buttonErrorText()} (the message keeps its buttons and stays tracked).
     */
    ButtonResponse onButton(ButtonIds.Action action, String sessionId, String clickerDiscordId);

    /**
     * The slash command {@code /link code:<code>} was used (DM or guild). The gateway has ALREADY acknowledged it
     * with {@code deferReply(true)} (ephemeral) before calling this.
     *
     * @param code              the code option as typed (not normalised)
     * @param discordUserId     Discord id of the user who ran the command
     * @param discordUserName   that user's current name (display only, may be null)
     * @return future with the ephemeral reply text (rendered); completes on any thread; the gateway sends it as
     * the deferred reply. A failed future (or an exception thrown by this method) is answered with
     * {@link GatewayConfig#linkErrorText()} and logged.
     */
    CompletableFuture<String> onLinkCommand(String code, String discordUserId, String discordUserName);

    /**
     * Coordinator addition to A7.1.4: the {@code [This isn't me]} button of an administrator's link notice
     * ({@link ButtonIds.Action#NOT_ME}) was pressed. The gateway has already acknowledged it ({@code deferEdit()}).
     * Decided asynchronously (one storage update): the link is removed only when the clicker is still the
     * approver of that very link and the button is not older than its validity.
     *
     * @param reference        the reference from the custom id ({@link ButtonIds#parse})
     * @param clickerDiscordId who pressed it
     * @return accepted = edit the message to the text and drop the button; rejected = ephemeral answer only. Never
     * completes exceptionally in the real listener; the default rejects (no such feature)
     */
    default CompletableFuture<ButtonResponse> onNotMe(String reference, String clickerDiscordId) {
        return CompletableFuture.completedFuture(ButtonResponse.rejected("This request is no longer valid."));
    }
}

package io.github.eylexlive.discord2fa.testing;

import java.util.stream.Collectors;
import java.util.Objects;
import io.github.eylexlive.discord2fa.discord.DeliveryResult;
import io.github.eylexlive.discord2fa.discord.DiscordGateway;
import io.github.eylexlive.discord2fa.discord.GatewayListener;
import io.github.eylexlive.discord2fa.discord.UserLookup;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Recording {@link DiscordGateway} for tests: no network, completed futures, configurable results. Shared fixture
 * for all packages' tests. Simulate {@code /link} by calling {@link #listener()} directly, and clicks with
 * {@link #click} (which applies the gateway's tracking rule) or {@code listener().onButton(...)}.
 *
 * <p>{@link #setDeferredSends(boolean)}: approval / code sends return incomplete futures until
 * {@link #completePendingSends()}, so the race "session ends before the DM is delivered" can be tested; a
 * {@link #resolveRequest} for an in-flight send leaves a tombstone that is applied (recorded as a RESOLVE call,
 * message not tracked) when the send completes successfully, as the {@link DiscordGateway} contract requires.
 */
public final class FakeGateway implements DiscordGateway {

    /** Kinds of recorded calls. */
    public enum Kind { APPROVAL, CODE, DM, ADMIN, RESOLVE, CHANNEL }

    /**
     * One recorded call.
     *
     * @param kind      which method
     * @param target    Discord id (or channel id for ADMIN, joined ids), may be null
     * @param sessionId session id, may be null
     * @param text      rendered text
     */
    public static final class Call {
        private final Kind kind;
        private final String target;
        private final String sessionId;
        private final String text;

        public Call(Kind kind, String target, String sessionId, String text) {
            this.kind = kind;
            this.target = target;
            this.sessionId = sessionId;
            this.text = text;
        }

        public Kind kind() {
            return kind;
        }

        public String target() {
            return target;
        }

        public String sessionId() {
            return sessionId;
        }

        public String text() {
            return text;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Call)) {
                return false;
            }
            Call that = (Call) o;
            return Objects.equals(kind, that.kind)
                    && Objects.equals(target, that.target)
                    && Objects.equals(sessionId, that.sessionId)
                    && Objects.equals(text, that.text);
        }

        @Override
        public int hashCode() {
            return Objects.hash(kind, target, sessionId, text);
        }

        @Override
        public String toString() {
            return "Call[kind=" + kind + ", target=" + target + ", sessionId=" + sessionId + ", text=" + text + "]";
        }
    }

    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private final ConcurrentHashMap<String, Boolean> tracked = new ConcurrentHashMap<>();
    private volatile GatewayListener listener;
    private volatile boolean ready = true;
    private volatile DeliveryResult nextResult = DeliveryResult.SENT;
    private volatile UserLookup lookupResult = UserLookup.found("someone");
    private volatile boolean started;
    private volatile boolean stopped;
    private volatile boolean deferredSends;
    private final List<PendingSend> pendingSends = new CopyOnWriteArrayList<>();
    private final ConcurrentHashMap<String, String> tombstones = new ConcurrentHashMap<>();

    private static final class PendingSend {
        private final String sessionId;
        private final CompletableFuture<DeliveryResult> future;

        private PendingSend(String sessionId, CompletableFuture<DeliveryResult> future) {
            this.sessionId = sessionId;
            this.future = future;
        }

        public String sessionId() {
            return sessionId;
        }

        public CompletableFuture<DeliveryResult> future() {
            return future;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof PendingSend)) {
                return false;
            }
            PendingSend that = (PendingSend) o;
            return Objects.equals(sessionId, that.sessionId)
                    && Objects.equals(future, that.future);
        }

        @Override
        public int hashCode() {
            return Objects.hash(sessionId, future);
        }

        @Override
        public String toString() {
            return "PendingSend[sessionId=" + sessionId + ", future=" + future + "]";
        }
    }

    /** @param deferred true: approval / code sends stay in flight until {@link #completePendingSends()} */
    public void setDeferredSends(boolean deferred) {
        this.deferredSends = deferred;
    }

    /**
     * Completes every in-flight approval / code send with the configured result (BOT_UNAVAILABLE when not
     * ready). A successful send whose session got a {@link #resolveRequest} meanwhile is resolved at once
     * (RESOLVE call recorded with the tombstone text) instead of being tracked.
     *
     * @return number of sends completed
     */
    public int completePendingSends() {
        int n = 0;
        for (PendingSend p : new ArrayList<>(pendingSends)) {
            pendingSends.remove(p);
            DeliveryResult r = result();
            String tomb = tombstones.remove(p.sessionId());
            if (r.isSuccess()) {
                if (tomb != null) {
                    calls.add(new Call(Kind.RESOLVE, null, p.sessionId(), tomb));
                } else {
                    tracked.put(p.sessionId(), Boolean.TRUE);
                }
            }
            p.future().complete(r);
            n++;
        }
        return n;
    }

    /** @return true if a resolveRequest is waiting for an in-flight send of the session */
    public boolean hasTombstone(String sessionId) {
        return tombstones.containsKey(sessionId);
    }

    /**
     * Simulates a click as the real gateway handles it: calls the listener; an {@code accepted} response forgets
     * the tracked message (it was edited), a {@code rejected} one keeps it; an exception yields
     * {@code rejected("<button error>")} and keeps it.
     *
     * @return the listener's response
     */
    public io.github.eylexlive.discord2fa.discord.ButtonResponse click(
            io.github.eylexlive.discord2fa.discord.ButtonIds.Action action, String sessionId, String clickerId) {
        io.github.eylexlive.discord2fa.discord.ButtonResponse response;
        try {
            response = listener.onButton(action, sessionId, clickerId);
        } catch (RuntimeException e) {
            return io.github.eylexlive.discord2fa.discord.ButtonResponse.rejected("<button error>");
        }
        if (response.accepted()) {
            tracked.remove(sessionId);
        }
        return response;
    }

    /** @param ready value of {@link #isReady()}; when false every send yields BOT_UNAVAILABLE */
    public void setReady(boolean ready) {
        this.ready = ready;
    }

    /** @param result result of subsequent sends while ready */
    public void setDeliveryResult(DeliveryResult result) {
        this.nextResult = result;
    }

    /** @param result result of {@link #sendDirectMessage} while ready (null = the general delivery result) */
    public void setDirectMessageResult(DeliveryResult result) {
        this.directResult = result;
    }

    /** @param result result of {@link #sendApprovalToChannel} while ready */
    public void setChannelResult(DeliveryResult result) {
        this.channelResult = result;
    }

    /** @param status value of {@link #status()} (null = derived from {@link #isReady()}) */
    public void setStatus(io.github.eylexlive.discord2fa.discord.GatewayStatus status) {
        this.status = status;
    }

    /** @param result result of {@link #lookupUser} */
    public void setLookupResult(UserLookup result) {
        this.lookupResult = result;
    }

    /** @return the registered listener */
    public GatewayListener listener() {
        return listener;
    }

    /** @return all recorded calls */
    public List<Call> calls() {
        return Collections.unmodifiableList(new ArrayList<>(calls));
    }

    /** @return recorded calls of one kind */
    public List<Call> calls(Kind kind) {
        return calls.stream().filter(c -> c.kind() == kind).collect(Collectors.collectingAndThen(Collectors.toList(), Collections::unmodifiableList));
    }

    /** @return true if a message is still tracked for the session (sent and not resolved) */
    public boolean isTracked(String sessionId) {
        return tracked.containsKey(sessionId);
    }

    /** @return whether start() / stop() were called */
    public boolean started() {
        return started;
    }

    public boolean stopped() {
        return stopped;
    }

    private volatile DeliveryResult directResult;
    private volatile DeliveryResult channelResult = DeliveryResult.SENT;
    private volatile io.github.eylexlive.discord2fa.discord.GatewayStatus status;

    private DeliveryResult result() {
        return ready ? nextResult : DeliveryResult.BOT_UNAVAILABLE;
    }

    @Override
    public CompletableFuture<DeliveryResult> sendApprovalToChannel(String channelId, String discordId,
                                                                   String sessionId, String text,
                                                                   String approveLabel, String denyLabel) {
        calls.add(new Call(Kind.CHANNEL, channelId + "|" + discordId, sessionId, text));
        DeliveryResult r = ready ? channelResult : DeliveryResult.BOT_UNAVAILABLE;
        if (r.isSuccess()) {
            tracked.put(sessionId, Boolean.TRUE);
        }
        return CompletableFuture.completedFuture(r);
    }

    @Override
    public io.github.eylexlive.discord2fa.discord.GatewayStatus status() {
        io.github.eylexlive.discord2fa.discord.GatewayStatus s = status;
        return s != null ? s : DiscordGateway.super.status();
    }

    @Override
    public void setListener(GatewayListener listener) {
        this.listener = listener;
    }

    @Override
    public CompletableFuture<Void> start() {
        started = true;
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public void stop() {
        stopped = true;
        ready = false;
    }

    @Override
    public boolean isReady() {
        return ready;
    }

    @Override
    public CompletableFuture<DeliveryResult> sendApprovalRequest(String discordId, String sessionId, String text,
                                                                 String approveLabel, String denyLabel) {
        calls.add(new Call(Kind.APPROVAL, discordId, sessionId, text));
        if (deferredSends) {
            return defer(sessionId);
        }
        DeliveryResult r = result();
        if (r.isSuccess()) {
            tracked.put(sessionId, Boolean.TRUE);
        }
        return CompletableFuture.completedFuture(r);
    }

    @Override
    public CompletableFuture<DeliveryResult> sendCode(String discordId, String sessionId, String text) {
        calls.add(new Call(Kind.CODE, discordId, sessionId, text));
        if (deferredSends) {
            return defer(sessionId);
        }
        DeliveryResult r = result();
        if (r.isSuccess()) {
            tracked.put(sessionId, Boolean.TRUE);
        }
        return CompletableFuture.completedFuture(r);
    }

    private CompletableFuture<DeliveryResult> defer(String sessionId) {
        CompletableFuture<DeliveryResult> f = new CompletableFuture<>();
        pendingSends.add(new PendingSend(sessionId, f));
        return f;
    }

    @Override
    public CompletableFuture<DeliveryResult> sendDirectMessage(String discordId, String text) {
        calls.add(new Call(Kind.DM, discordId, null, text));
        DeliveryResult direct = directResult;
        return CompletableFuture.completedFuture(ready && direct != null ? direct : result());
    }

    /** A7: link notices sent ({discordId, text, customId, label}); also recorded as a DM call. */
    public final List<String[]> notices = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** A7: queries of {@link #searchMembers}. */
    public final List<String> searches = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile io.github.eylexlive.discord2fa.discord.MemberSearch searchResult =
            io.github.eylexlive.discord2fa.discord.MemberSearch.of(
                    io.github.eylexlive.discord2fa.discord.MemberSearch.Status.NO_SERVERS, "none");

    /** @param result A7: the answer of the next searches */
    public void setSearchResult(io.github.eylexlive.discord2fa.discord.MemberSearch result) {
        this.searchResult = result;
    }

    @Override
    public CompletableFuture<io.github.eylexlive.discord2fa.discord.MemberSearch> searchMembers(String query, int limit) {
        searches.add(query);
        if (!ready) {
            return CompletableFuture.completedFuture(io.github.eylexlive.discord2fa.discord.MemberSearch.of(
                    io.github.eylexlive.discord2fa.discord.MemberSearch.Status.BOT_UNAVAILABLE, "offline"));
        }
        return CompletableFuture.completedFuture(searchResult);
    }

    @Override
    public CompletableFuture<DeliveryResult> sendLinkNotice(String discordId, String text, String customId,
                                                            String buttonLabel) {
        notices.add(new String[] {discordId, text, customId, buttonLabel});
        return sendDirectMessage(discordId, text);
    }

    /** A7: presses [This isn't me] as the real gateway does (listener decides asynchronously). */
    public io.github.eylexlive.discord2fa.discord.ButtonResponse clickNotMe(String customId, String clickerId) {
        io.github.eylexlive.discord2fa.discord.ButtonIds.Parsed parsed =
                io.github.eylexlive.discord2fa.discord.ButtonIds.parse(customId).orElseThrow(IllegalArgumentException::new);
        return listener.onNotMe(parsed.sessionId(), clickerId).join();
    }

    @Override
    public CompletableFuture<Void> notifyAdmins(Collection<String> adminIds, String channelId, String text) {
        calls.add(new Call(Kind.ADMIN, String.join(",", adminIds) + "|" + channelId, null, text));
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<Void> resolveRequest(String sessionId, String finalText) {
        if (tracked.remove(sessionId) != null) {
            calls.add(new Call(Kind.RESOLVE, null, sessionId, finalText));
        } else if (pendingSends.stream().anyMatch(p -> p.sessionId().equals(sessionId))) {
            tombstones.put(sessionId, finalText);
        }
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<UserLookup> lookupUser(String discordId) {
        if (!io.github.eylexlive.discord2fa.core.DiscordIds.isValidSnowflake(discordId)) {
            return CompletableFuture.completedFuture(UserLookup.of(UserLookup.Status.INVALID_ID));
        }
        if (!ready) {
            return CompletableFuture.completedFuture(UserLookup.of(UserLookup.Status.BOT_UNAVAILABLE));
        }
        return CompletableFuture.completedFuture(lookupResult);
    }
}

package io.github.eylexlive.discord2fa.discord;

import io.github.eylexlive.discord2fa.core.CodeGenerator;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.components.MessageTopLevelComponent;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.SelfUser;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.concrete.PrivateChannel;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.entities.channel.unions.MessageChannelUnion;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.interactions.IntegrationType;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.build.CommandData;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.requests.RestAction;
import net.dv8tion.jda.api.requests.restaction.CacheRestAction;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;
import net.dv8tion.jda.api.requests.restaction.MessageEditAction;
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction;
import net.dv8tion.jda.api.requests.restaction.WebhookMessageEditAction;
import net.dv8tion.jda.api.requests.restaction.interactions.MessageEditCallbackAction;
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction;
import net.dv8tion.jda.api.utils.data.DataObject;
import net.dv8tion.jda.internal.requests.RestActionImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedConstruction;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link JdaGateway} against Mockito mocks of the JDA 6.7.0 interfaces. No network, no token, no server: the
 * {@link JdaGateway.JdaFactory} seam returns a mock instead of calling {@code JDABuilder.build()}.
 */
class JdaGatewayTest {

    static final String TOKEN = "TEST-TOKEN-VALUE-never-logged";
    static final String USER = "123456789012345678";
    static final String OTHER = "876543210987654321";
    static final String ADMIN = "1234567890123456789";

    private final List<LogRecord> records = new CopyOnWriteArrayList<>();
    private Logger logger;
    private JDA jda;
    private JdaGateway gateway;
    private GatewayListener listener;
    private final AtomicInteger factoryCalls = new AtomicInteger();

    @BeforeEach
    void setUp() {
        logger = Logger.getLogger("discord2fa-test-" + System.nanoTime());
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        jda = mock(JDA.class);
        when(jda.getStatus()).thenReturn(JDA.Status.CONNECTED);
        listener = mock(GatewayListener.class);
        gateway = newGateway(config(TOKEN));
        gateway.setListener(listener);
    }

    @AfterEach
    void tearDown() {
        gateway.stop();
        for (LogRecord r : records) {
            String text = String.valueOf(r.getMessage()) + " " + (r.getThrown() == null ? "" : r.getThrown());
            assertFalse(text.contains(TOKEN), "token logged: " + text);
            assertFalse(text.contains("ABC123"), "code logged: " + text);
        }
    }

    private static GatewayConfig config(String token) {
        return new GatewayConfig(token, true, "watching", "the server", "Link your account", "The code",
                "BUTTON-ERROR", "LINK-ERROR", "REQUEST-INVALID", Duration.ofSeconds(2));
    }

    private JdaGateway newGateway(GatewayConfig config) {
        return new JdaGateway(config, logger, (token, http, callbacks, events, activity, eventListener) -> {
            factoryCalls.incrementAndGet();
            assertEquals(TOKEN, token);
            assertTrue(eventListener instanceof JdaGateway.Events);
            return jda;
        }, () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()), 0L, 3);
    }

    // ------------------------------------------------------------------------------------------- mock helpers

    @SuppressWarnings("unchecked")
    static <T, A extends RestAction<T>> A succeeding(Class<?> type, T value) {
        A action = (A) mock(type, RETURNS_SELF);
        doAnswer(inv -> {
            ((Consumer<T>) inv.getArgument(0)).accept(value);
            return null;
        }).when(action).queue(any(), any());
        return action;
    }

    @SuppressWarnings("unchecked")
    static <A extends RestAction<?>> A failing(Class<?> type, Throwable error) {
        A action = (A) mock(type, RETURNS_SELF);
        doAnswer(inv -> {
            ((Consumer<Throwable>) inv.getArgument(1)).accept(error);
            return null;
        }).when(action).queue(any(), any());
        return action;
    }

    /** Captures the callbacks so the test decides when the request finishes. */
    static final class Held<T> {
        volatile Consumer<T> success;
        volatile Consumer<Throwable> failure;
    }

    @SuppressWarnings("unchecked")
    static <T, A extends RestAction<T>> A held(Class<?> type, Held<T> holder) {
        A action = (A) mock(type, RETURNS_SELF);
        doAnswer(inv -> {
            holder.success = (Consumer<T>) inv.getArgument(0);
            holder.failure = (Consumer<Throwable>) inv.getArgument(1);
            return null;
        }).when(action).queue(any(), any());
        return action;
    }

    private void startReady() throws Exception {
        SelfUser self = mock(SelfUser.class);
        when(self.getName()).thenReturn("TestBot");
        when(jda.getSelfUser()).thenReturn(self);
        RestAction<?> upsert = mock(RestAction.class, RETURNS_SELF);
        doReturn(upsert).when(jda).upsertCommand(any(CommandData.class));
        CompletableFuture<Void> started = gateway.start();
        long until = System.currentTimeMillis() + 5000;
        while (!gateway.isReady() && System.currentTimeMillis() < until) {
            Thread.sleep(5);
        }
        assertTrue(gateway.isReady(), "factory result not adopted");
        assertFalse(started.isDone(), "start completes on ReadyEvent, not on build()");
        ReadyEvent ready = mock(ReadyEvent.class);
        when(ready.getJDA()).thenReturn(jda);
        gateway.events().onReady(ready);
        started.get(2, TimeUnit.SECONDS);
    }

    /** DM chain: retrieveUserById → openPrivateChannel → sendMessage, with the given send action. */
    private PrivateChannel dmChain(MessageCreateAction send) {
        User user = mock(User.class);
        PrivateChannel channel = mock(PrivateChannel.class);
        CacheRestAction<User> retrieve = succeeding(CacheRestAction.class, user);
        doReturn(retrieve).when(jda).retrieveUserById(anyLong());
        CacheRestAction<PrivateChannel> open = succeeding(CacheRestAction.class, channel);
        doReturn(open).when(user).openPrivateChannel();
        doReturn(send).when(channel).sendMessage(any(CharSequence.class));
        return channel;
    }

    private static Message message(long id) {
        Message m = mock(Message.class);
        when(m.getIdLong()).thenReturn(id);
        return m;
    }

    private MessageEditAction editAction(PrivateChannel channel) {
        MessageEditAction edit = succeeding(MessageEditAction.class, mock(Message.class));
        doReturn(edit).when(channel).editMessageById(anyLong(), any(CharSequence.class));
        return edit;
    }

    // ------------------------------------------------------------------------------------------- lifecycle

    @Test
    void startRegistersLinkWithUpsertOnlyAndCompletesOnReady() throws Exception {
        startReady();
        assertEquals(1, factoryCalls.get());
        ArgumentCaptor<CommandData> cmd = ArgumentCaptor.forClass(CommandData.class);
        verify(jda).upsertCommand(cmd.capture());
        verify(jda, never()).updateCommands();
        assertEquals(GatewayConfig.LINK_COMMAND, cmd.getValue().getName());
        assertTrue(gateway.start() == gateway.start(), "start is one-shot");
    }

    @Test
    void linkCommandDefinition() {
        SlashCommandData cmd = gateway.linkCommand();
        assertEquals("link", cmd.getName());
        assertEquals("Link your account", cmd.getDescription());
        assertEquals(EnumSet.of(InteractionContextType.GUILD, InteractionContextType.BOT_DM), cmd.getContexts());
        assertEquals(EnumSet.of(IntegrationType.GUILD_INSTALL), cmd.getIntegrationTypes());
        assertEquals(1, cmd.getOptions().size());
        OptionData code = cmd.getOptions().get(0);
        assertEquals("code", code.getName());
        assertTrue(code.isRequired());
        assertEquals(Integer.valueOf(JdaGateway.MAX_LINK_CODE_LENGTH), code.getMaxLength());
    }

    /**
     * Follow-up 22 Nov: the /link definition is upserted on every ready, never skipped because a command of that name
     * exists (JDA's upsertCommand is Discord's create-or-overwrite POST), so a changed description reaches Discord on
     * the next start. The option description comes from the config text (bundled default fits both ways to get a
     * code).
     */
    @Test
    void theLinkCommandIsUpsertedWithTheCurrentDescriptionOnEveryReady() throws Exception {
        startReady();
        ReadyEvent again = mock(ReadyEvent.class);
        when(again.getJDA()).thenReturn(jda);
        gateway.events().onReady(again);
        ArgumentCaptor<CommandData> cmd = ArgumentCaptor.forClass(CommandData.class);
        verify(jda, org.mockito.Mockito.times(2)).upsertCommand(cmd.capture());
        verify(jda, never()).retrieveCommands();
        verify(jda, never()).updateCommands();
        SlashCommandData data = (SlashCommandData) cmd.getValue();
        assertEquals("The code", data.getOptions().get(0).getDescription(), "the configured text, as given");

        org.bukkit.configuration.file.YamlConfiguration bundled;
        try (java.io.InputStream in = getClass().getClassLoader().getResourceAsStream("config.yml")) {
            bundled = io.github.eylexlive.discord2fa.config.YamlFiles.load(in);
        }
        String option = bundled.getString("v4-messages.discord.command-option-description");
        assertEquals("The link code you were given in Minecraft", option);
        assertFalse(option.contains("/discord2fa enable"), "fits the admin code too");
        String command = bundled.getString("v4-messages.discord.command-description");
        assertTrue(command.length() <= 100 && option.length() <= 100);
        JdaGateway fresh = newGateway(new GatewayConfig(TOKEN, true, "watching", "the server", command, option,
                "BUTTON-ERROR", "LINK-ERROR", "REQUEST-INVALID", Duration.ofSeconds(2)));
        assertEquals(option, fresh.linkCommand().getOptions().get(0).getDescription());
        assertEquals(command, fresh.linkCommand().getDescription());
        fresh.stop();
    }

    @Test
    void longDescriptionsAreCut() {
        String long150 = String.join("", Collections.nCopies(150, "x"));
        assertEquals(100, JdaGateway.description(long150).length());
        assertEquals("-", JdaGateway.description("  "));
    }

    @Test
    void blankTokenFailsWithoutTouchingJda() {
        JdaGateway g = newGateway(config("  "));
        CompletableFuture<Void> f = g.start();
        assertTrue(f.isCompletedExceptionally());
        assertEquals(0, factoryCalls.get());
        assertFalse(g.isReady());
        g.stop();
    }

    /** Integration (I): without a token Discord2FA never calls start(); every call must still answer, never throw. */
    @Test
    void neverStartedGatewayAnswersEverythingWithoutThrowing() throws Exception {
        JdaGateway g = new JdaGateway(config(""), logger); // the public constructor, as Discord2FA builds it
        g.setListener(listener);
        assertFalse(g.isReady());
        assertEquals(DeliveryResult.BOT_UNAVAILABLE,
                g.sendApprovalRequest(USER, "0123456789abcdef0123456789abcdef", "text", "Approve", "Deny")
                        .get(1, TimeUnit.SECONDS));
        assertEquals(DeliveryResult.BOT_UNAVAILABLE,
                g.sendCode(USER, "0123456789abcdef0123456789abcdef", "text").get(1, TimeUnit.SECONDS));
        assertEquals(DeliveryResult.BOT_UNAVAILABLE, g.sendDirectMessage(USER, "text").get(1, TimeUnit.SECONDS));
        assertEquals(UserLookup.Status.BOT_UNAVAILABLE, g.lookupUser(USER).get(1, TimeUnit.SECONDS).status());
        assertNull(g.notifyAdmins(Arrays.asList(ADMIN), "", "text").get(1, TimeUnit.SECONDS));
        assertNull(g.notifyAdmins(Arrays.asList(ADMIN), "123456789012345670", "text").get(1, TimeUnit.SECONDS));
        assertNull(g.resolveRequest("0123456789abcdef0123456789abcdef", "done").get(1, TimeUnit.SECONDS));
        g.stop();
        g.stop();
        assertFalse(g.isReady());
        assertEquals(0, factoryCalls.get());
    }

    @Test
    void loginFailureCompletesExceptionallyAndStaysUnavailable() throws Exception {
        JdaGateway g = new JdaGateway(config(TOKEN), logger, (t, h, c, e, a, l) -> {
            throw new net.dv8tion.jda.api.exceptions.InvalidTokenException();
        }, System::currentTimeMillis, 0L, 1);
        CompletableFuture<Void> f = g.start();
        ExecutionException ex = assertThrows(ExecutionException.class, () -> f.get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof net.dv8tion.jda.api.exceptions.InvalidTokenException);
        assertFalse(g.isReady());
        assertEquals(DeliveryResult.BOT_UNAVAILABLE, g.sendDirectMessage(USER, "hi").get(1, TimeUnit.SECONDS));
        g.stop();
    }

    @Test
    void isReadyFollowsJdaStatus() throws Exception {
        startReady();
        when(jda.getStatus()).thenReturn(JDA.Status.WAITING_TO_RECONNECT);
        assertFalse(gateway.isReady());
        assertEquals(DeliveryResult.BOT_UNAVAILABLE, gateway.sendDirectMessage(USER, "hi").get());
        verify(jda, never()).retrieveUserById(anyLong());
        when(jda.getStatus()).thenReturn(JDA.Status.CONNECTED);
        assertTrue(gateway.isReady());
    }

    @Test
    void stopIsBoundedCompletesLeftoversAndLeaksNoThreads() throws Exception {
        startReady();
        Held<User> hold = new Held<>();
        CacheRestAction<User> hanging = held(CacheRestAction.class, hold);
        doReturn(hanging).when(jda).retrieveUserById(anyLong());
        CompletableFuture<DeliveryResult> pending = gateway.sendDirectMessage(USER, "hello");
        long until = System.currentTimeMillis() + 2000;
        while (hold.success == null && System.currentTimeMillis() < until) {
            Thread.sleep(5);
        }
        assertFalse(pending.isDone());
        long t0 = System.nanoTime();
        gateway.stop(); // awaitShutdown is false on the mock: forced shutdownNow
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertTrue(ms < 5000, "stop took " + ms + " ms");
        verify(jda).shutdown();
        verify(jda).shutdownNow();
        assertEquals(DeliveryResult.BOT_UNAVAILABLE, pending.get(1, TimeUnit.SECONDS));
        assertFalse(gateway.isReady());
        assertEquals(0, gateway.outstandingCount());
        gateway.stop(); // idempotent
        verify(jda, times(1)).shutdown();
        Thread.sleep(200);
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            String n = t.getName();
            assertFalse(t.isAlive() && (n.startsWith("Discord2FA-Discord-") || n.startsWith("Discord2FA-JDA-")),
                    "leaked thread " + n);
        }
        assertTrue(gateway.start().isCompletedExceptionally() || gateway.start().isDone());
    }

    @Test
    void stopWithoutForcingWhenJdaShutsDownInTime() throws Exception {
        when(jda.awaitShutdown(anyLong(), any(TimeUnit.class))).thenReturn(true);
        startReady();
        gateway.stop();
        verify(jda).shutdown();
        verify(jda, never()).shutdownNow();
    }

    // ------------------------------------------------------------------------------------------- sends

    @Test
    void approvalRequestCarriesButtonIdsAndIsTrackedAfterSuccess() throws Exception {
        startReady();
        MessageCreateAction send = succeeding(MessageCreateAction.class, message(42L));
        PrivateChannel channel = dmChain(send);
        String sid = new CodeGenerator().sessionId();
        DeliveryResult r = gateway.sendApprovalRequest(USER, sid, "Login?", "Approve", "Deny")
                .get(5, TimeUnit.SECONDS);
        assertEquals(DeliveryResult.SENT, r);
        verify(jda).retrieveUserById(Long.parseUnsignedLong(USER));
        verify(channel).sendMessage("Login?");
        ArgumentCaptor<MessageTopLevelComponent> rows = ArgumentCaptor.forClass(MessageTopLevelComponent.class);
        verify(send).setComponents(rows.capture());
        ActionRow row = (ActionRow) rows.getValue();
        List<String> ids = new ArrayList<>();
        for (Button b : row.getButtons()) {
            ids.add(b.getCustomId());
        }
        assertEquals(Arrays.asList(ButtonIds.approve(sid), ButtonIds.deny(sid)), ids);
        RequestTracker.Entry<MessageChannel> e = gateway.tracker().get(sid);
        assertTrue(e.isTracked());
        assertEquals(42L, e.messageId);
        assertEquals(USER, e.recipientId);
    }

    @Test
    void failureCodesMapToDeliveryResults() throws Exception {
        startReady();
        int[] codes = {50278, 50007, 50001, 50013};
        DeliveryResult[] expected = {DeliveryResult.NO_MUTUAL_GUILD, DeliveryResult.DMS_CLOSED,
                DeliveryResult.MISSING_ACCESS, DeliveryResult.ERROR}; // 50001: own result since A3.3
        for (int i = 0; i < codes.length; i++) {
            MessageCreateAction send = failing(MessageCreateAction.class, FailuresTest.discordError(codes[i]));
            dmChain(send);
            String sid = "s" + i;
            assertEquals(expected[i], gateway.sendCode(USER, sid, "code").get(5, TimeUnit.SECONDS), "code " + codes[i]);
            assertNull(gateway.tracker().get(sid), "failed sends are not tracked");
        }
        CacheRestAction<User> unknown = failing(CacheRestAction.class, FailuresTest.discordError(10013));
        doReturn(unknown).when(jda).retrieveUserById(anyLong());
        assertEquals(DeliveryResult.UNKNOWN_USER, gateway.sendDirectMessage(USER, "x").get(5, TimeUnit.SECONDS));
        CacheRestAction<User> stopping = failing(CacheRestAction.class,
                new java.util.concurrent.RejectedExecutionException());
        doReturn(stopping).when(jda).retrieveUserById(anyLong());
        assertEquals(DeliveryResult.BOT_UNAVAILABLE, gateway.sendDirectMessage(USER, "x").get(5, TimeUnit.SECONDS));
    }

    @Test
    void invalidInputIsRefusedBeforeDiscord() throws Exception {
        startReady();
        assertEquals(DeliveryResult.UNKNOWN_USER, gateway.sendDirectMessage("12345", "x").get());
        assertEquals(DeliveryResult.UNKNOWN_USER, gateway.sendDirectMessage("abc", "x").get());
        assertEquals(DeliveryResult.ERROR, gateway.sendDirectMessage(USER, "").get());
        String tooLong = String.join("", Collections.nCopies(2001, "y"));
        assertEquals(DeliveryResult.ERROR, gateway.sendDirectMessage(USER, tooLong).get());
        assertEquals(DeliveryResult.ERROR, gateway.sendApprovalRequest(USER, "a:b", "x", "A", "D").get());
        String label81 = String.join("", Collections.nCopies(81, "l"));
        assertEquals(DeliveryResult.ERROR, gateway.sendApprovalRequest(USER, "s", "x", label81, "D").get());
        verify(jda, never()).retrieveUserById(anyLong());
    }

    @Test
    void dmTooFastIsRetriedOnceAfterSlowingDown() throws Exception {
        startReady();
        MessageCreateAction tooFast = failing(MessageCreateAction.class, FailuresTest.discordError(40003));
        MessageCreateAction ok = succeeding(MessageCreateAction.class, message(7L));
        PrivateChannel channel = dmChain(tooFast);
        doReturn(tooFast).doReturn(ok).when(channel).sendMessage(any(CharSequence.class));
        assertEquals(DeliveryResult.SENT, gateway.sendDirectMessage(USER, "hi").get(10, TimeUnit.SECONDS));
        verify(channel, times(2)).sendMessage(any(CharSequence.class));

        doReturn(tooFast).when(channel).sendMessage(any(CharSequence.class));
        // still 40003 after the one retry: reported as RATE_LIMITED (spec A3.3; was ERROR)
        assertEquals(DeliveryResult.RATE_LIMITED, gateway.sendDirectMessage(USER, "hi").get(15, TimeUnit.SECONDS));
    }

    // ------------------------------------------------------------------------------------------- resolve

    @Test
    void resolveEditsTrackedMessageByIdAndForgetsIt() throws Exception {
        startReady();
        PrivateChannel channel = dmChain(succeeding(MessageCreateAction.class, message(42L)));
        MessageEditAction edit = editAction(channel);
        assertEquals(DeliveryResult.SENT, gateway.sendCode(USER, "sid", "code").get(5, TimeUnit.SECONDS));
        gateway.resolveRequest("sid", "Expired").get(5, TimeUnit.SECONDS);
        verify(channel).editMessageById(42L, "Expired");
        verify(edit).setComponents(Collections.<MessageTopLevelComponent>emptyList());
        assertNull(gateway.tracker().get("sid"));
        gateway.resolveRequest("sid", "Again").get(1, TimeUnit.SECONDS);
        verify(channel, times(1)).editMessageById(anyLong(), any(CharSequence.class));
    }

    @Test
    void resolveWhileInFlightIsAppliedWhenTheSendSucceeds() throws Exception {
        startReady();
        Held<Message> sending = new Held<>();
        MessageCreateAction send = held(MessageCreateAction.class, sending);
        PrivateChannel channel = dmChain(send);
        MessageEditAction edit = editAction(channel);
        CompletableFuture<DeliveryResult> f = gateway.sendApprovalRequest(USER, "sid", "Login?", "A", "D");
        long until = System.currentTimeMillis() + 2000;
        while (sending.success == null && System.currentTimeMillis() < until) {
            Thread.sleep(5);
        }
        gateway.resolveRequest("sid", "Verified in game").get(1, TimeUnit.SECONDS);
        assertTrue(gateway.tracker().get("sid").isTombstoned());
        sending.success.accept(message(99L));
        assertEquals(DeliveryResult.SENT, f.get(5, TimeUnit.SECONDS));
        verify(channel).editMessageById(99L, "Verified in game");
        verify(edit).setComponents(Collections.<MessageTopLevelComponent>emptyList());
        assertNull(gateway.tracker().get("sid"));
    }

    // ------------------------------------------------------------------------------------------- buttons

    private static final class Click {
        ButtonInteractionEvent event;
        MessageEditCallbackAction defer;
        InteractionHook hook;
        WebhookMessageEditAction<Message> edit;
        WebhookMessageCreateAction<Message> ephemeral;
        MessageChannelUnion channel;
    }

    @SuppressWarnings("unchecked")
    private Click click(String componentId, String clickerId) {
        Click c = new Click();
        c.event = mock(ButtonInteractionEvent.class);
        when(c.event.getComponentId()).thenReturn(componentId);
        User clicker = mock(User.class);
        when(clicker.getId()).thenReturn(clickerId);
        when(c.event.getUser()).thenReturn(clicker);
        when(c.event.getMessageIdLong()).thenReturn(42L);
        c.defer = mock(MessageEditCallbackAction.class, RETURNS_SELF);
        when(c.event.deferEdit()).thenReturn(c.defer);
        c.hook = mock(InteractionHook.class);
        when(c.event.getHook()).thenReturn(c.hook);
        c.edit = succeeding(WebhookMessageEditAction.class, mock(Message.class));
        doReturn(c.edit).when(c.hook).editOriginal(anyString());
        c.ephemeral = mock(WebhookMessageCreateAction.class, RETURNS_SELF);
        doReturn(c.ephemeral).when(c.hook).sendMessage(anyString());
        c.channel = mock(MessageChannelUnion.class);
        when(c.event.getChannel()).thenReturn(c.channel);
        return c;
    }

    private String sentTrackedApproval(String sid) throws Exception {
        dmChain(succeeding(MessageCreateAction.class, message(42L)));
        assertEquals(DeliveryResult.SENT, gateway.sendApprovalRequest(USER, sid, "Login?", "A", "D")
                .get(5, TimeUnit.SECONDS));
        return sid;
    }

    @Test
    void acceptedClickAcknowledgesFirstThenEditsThroughHook() throws Exception {
        startReady();
        String sid = sentTrackedApproval("sid1");
        when(listener.onButton(ButtonIds.Action.APPROVE, sid, USER)).thenReturn(ButtonResponse.accepted("Approved"));
        Click c = click(ButtonIds.approve(sid), USER);
        gateway.handleButton(c.event);
        InOrder order = inOrder(c.defer, listener, c.hook);
        order.verify(c.defer).queue(any(), any());
        order.verify(listener).onButton(ButtonIds.Action.APPROVE, sid, USER);
        order.verify(c.hook).editOriginal("Approved");
        verify(c.edit).setComponents(Collections.<MessageTopLevelComponent>emptyList());
        assertNull(gateway.tracker().get(sid), "accepted click forgets the tracking");
        verify(c.hook, never()).sendMessage(anyString());
    }

    @Test
    void notMeClicksGoToTheListenerWithoutTrackingAndEditOrAnswerAsDecided() throws Exception {
        // A7 coordinator addition: [This isn't me] is stateless (works after a restart): no tracker, async decision
        startReady();
        String ref = "0123456789abcdef0123456789abcdef.abcdef0123456789";
        when(listener.onNotMe(ref, USER)).thenReturn(java.util.concurrent.CompletableFuture.completedFuture(
                ButtonResponse.accepted("Removed")));
        Click c = click(ButtonIds.notMe(ref), USER);
        gateway.handleButton(c.event);
        InOrder order = inOrder(c.defer, listener, c.hook);
        order.verify(c.defer).queue(any(), any());
        order.verify(listener).onNotMe(ref, USER);
        order.verify(c.hook).editOriginal("Removed");
        verify(c.edit).setComponents(Collections.<MessageTopLevelComponent>emptyList());
        verify(listener, never()).onButton(any(), anyString(), anyString());

        when(listener.onNotMe(ref, OTHER)).thenReturn(java.util.concurrent.CompletableFuture.completedFuture(
                ButtonResponse.rejected("No")));
        Click d = click(ButtonIds.notMe(ref), OTHER);
        gateway.handleButton(d.event);
        verify(d.hook).sendMessage("No");
        verify(d.ephemeral).setEphemeral(true);
        verify(d.hook, never()).editOriginal(anyString());
    }

    @Test
    void clickByAnotherUserIsRejectedWithoutAskingTheListener() throws Exception {
        startReady();
        String sid = sentTrackedApproval("sid2");
        Click c = click(ButtonIds.approve(sid), OTHER);
        gateway.handleButton(c.event);
        verify(c.defer).queue(any(), any());
        verifyNoInteractions(listener);
        verify(c.hook).sendMessage("REQUEST-INVALID"); // spec 5.3.7 (B.md request 1, resolved by I)
        verify(c.ephemeral).setEphemeral(true);
        assertTrue(gateway.tracker().get(sid).isTracked(), "a rejected click keeps the tracking");
    }

    @Test
    void rejectedClickAnswersEphemerallyAndKeepsTracking() throws Exception {
        startReady();
        String sid = sentTrackedApproval("sid3");
        when(listener.onButton(ButtonIds.Action.DENY, sid, USER))
                .thenReturn(ButtonResponse.rejected("This request is no longer valid."));
        Click c = click(ButtonIds.deny(sid), USER);
        gateway.handleButton(c.event);
        verify(c.hook).sendMessage("This request is no longer valid.");
        verify(c.ephemeral).setEphemeral(true);
        verify(c.hook, never()).editOriginal(anyString());
        assertTrue(gateway.tracker().get(sid).isTracked());
    }

    @Test
    void unknownSessionGoesToTheListener() throws Exception {
        startReady();
        when(listener.onButton(any(), anyString(), anyString())).thenReturn(ButtonResponse.rejected("invalid"));
        Click c = click(ButtonIds.approve("expired-session"), USER);
        gateway.handleButton(c.event);
        verify(listener).onButton(ButtonIds.Action.APPROVE, "expired-session", USER);
        verify(c.hook).sendMessage("invalid");
    }

    @Test
    void listenerExceptionGivesButtonErrorText() throws Exception {
        startReady();
        when(listener.onButton(any(), anyString(), anyString())).thenThrow(new IllegalStateException("boom"));
        Click c = click(ButtonIds.approve("s"), USER);
        gateway.handleButton(c.event);
        verify(c.hook).sendMessage("BUTTON-ERROR");
        doReturn(null).when(listener).onButton(any(), anyString(), anyString());
        Click c2 = click(ButtonIds.approve("s"), USER);
        gateway.handleButton(c2.event);
        verify(c2.hook).sendMessage("BUTTON-ERROR");
    }

    @Test
    void foreignButtonIdsAreIgnoredCompletely() throws Exception {
        startReady();
        for (String id : new String[]{"other:approve:x", "d2fa:maybe:x", null}) {
            Click c = click(id, USER);
            gateway.handleButton(c.event);
            verify(c.event, never()).deferEdit();
        }
        verifyNoInteractions(listener);
    }

    @Test
    void failedHookEditFallsBackToEditById() throws Exception {
        startReady();
        when(listener.onButton(any(), anyString(), anyString())).thenReturn(ButtonResponse.accepted("Approved"));
        Click c = click(ButtonIds.approve("s"), USER);
        WebhookMessageEditAction<Message> gone = failing(WebhookMessageEditAction.class,
                FailuresTest.discordError(10015));
        doReturn(gone).when(c.hook).editOriginal(anyString());
        MessageEditAction byId = succeeding(MessageEditAction.class, mock(Message.class));
        doReturn(byId).when(c.channel).editMessageById(anyLong(), any(CharSequence.class));
        gateway.handleButton(c.event);
        verify(c.channel).editMessageById(42L, "Approved");
        verify(byId).setComponents(Collections.<MessageTopLevelComponent>emptyList());
    }

    // ------------------------------------------------------------------------------------------- /link

    private static final class Slash {
        SlashCommandInteractionEvent event;
        ReplyCallbackAction defer;
        InteractionHook hook;
        WebhookMessageEditAction<Message> reply;
    }

    @SuppressWarnings("unchecked")
    private Slash slash(String name, String code) {
        Slash s = new Slash();
        s.event = mock(SlashCommandInteractionEvent.class);
        when(s.event.getName()).thenReturn(name);
        s.defer = mock(ReplyCallbackAction.class, RETURNS_SELF);
        when(s.event.deferReply(true)).thenReturn(s.defer);
        s.hook = mock(InteractionHook.class);
        when(s.event.getHook()).thenReturn(s.hook);
        User user = mock(User.class);
        when(user.getId()).thenReturn(USER);
        when(user.getName()).thenReturn("someone");
        when(s.event.getUser()).thenReturn(user);
        if (code != null) {
            OptionMapping option = mock(OptionMapping.class);
            when(option.getAsString()).thenReturn(code);
            when(s.event.getOption(GatewayConfig.LINK_OPTION)).thenReturn(option);
        }
        s.reply = mock(WebhookMessageEditAction.class, RETURNS_SELF);
        doReturn(s.reply).when(s.hook).editOriginal(anyString());
        return s;
    }

    @Test
    void linkDefersEphemerallyThenAnswersWithListenerText() throws Exception {
        startReady();
        when(listener.onLinkCommand("ABC123", USER, "someone"))
                .thenReturn(CompletableFuture.completedFuture("Linked"));
        Slash s = slash("link", "ABC123");
        gateway.handleSlash(s.event);
        InOrder order = inOrder(s.event, listener, s.hook);
        order.verify(s.event).deferReply(true);
        order.verify(listener).onLinkCommand("ABC123", USER, "someone");
        order.verify(s.hook).editOriginal("Linked");
    }

    @Test
    void linkFailuresGiveLinkErrorText() throws Exception {
        startReady();
        CompletableFuture<String> failed = new CompletableFuture<>();
        failed.completeExceptionally(new RuntimeException("storage down"));
        when(listener.onLinkCommand(anyString(), anyString(), anyString())).thenReturn(failed);
        Slash s = slash("link", "ABC123");
        gateway.handleSlash(s.event);
        verify(s.hook).editOriginal("LINK-ERROR");

        when(listener.onLinkCommand(anyString(), anyString(), anyString())).thenThrow(new IllegalStateException("x"));
        Slash s2 = slash("link", null);
        gateway.handleSlash(s2.event);
        verify(s2.hook).editOriginal("LINK-ERROR");
    }

    @Test
    void listenerFailuresNeverAttachPrivateInputToLogs() throws Exception {
        startReady();
        String ref = "0123456789abcdef0123456789abcdef.abcdef0123456789";
        RuntimeException failure = new RuntimeException("ABC123 " + USER, new IllegalStateException(TOKEN));
        when(listener.onButton(any(), anyString(), anyString())).thenThrow(failure);
        CompletableFuture<ButtonResponse> notMe = new CompletableFuture<>();
        when(listener.onNotMe(ref, USER)).thenReturn(notMe);
        CompletableFuture<String> link = new CompletableFuture<>();
        when(listener.onLinkCommand(anyString(), anyString(), anyString())).thenReturn(link).thenThrow(failure);
        records.clear();
        gateway.handleButton(click(ButtonIds.approve("sid"), USER).event);
        Click notice = click(ButtonIds.notMe(ref), USER);
        gateway.handleButton(notice.event);
        notMe.completeExceptionally(failure);
        verify(notice.hook).sendMessage("BUTTON-ERROR");
        gateway.handleSlash(slash("link", "ABC123").event);
        link.completeExceptionally(failure);
        gateway.handleSlash(slash("link", "ABC123").event);
        assertEquals(4, records.stream().filter(r -> r.getLevel() == Level.WARNING).count());
        for (LogRecord r : records) {
            assertNull(r.getThrown(), "exceptions can include the typed code and Discord id");
            assertFalse(r.getMessage().contains(USER));
        }
    }

    @Test
    void lateLinkAnswerArrivesOnce() throws Exception {
        startReady();
        CompletableFuture<String> later = new CompletableFuture<>();
        when(listener.onLinkCommand(anyString(), anyString(), anyString())).thenReturn(later);
        Slash s = slash("link", "ABC123");
        gateway.handleSlash(s.event);
        verify(s.hook, never()).editOriginal(anyString());
        later.complete("Linked");
        verify(s.hook, times(1)).editOriginal("Linked");
    }

    /** A5.1.1 (P6): a guild /link of another plugin on the same token is never answered. */
    @Test
    void guildLinkCommandOfAnotherPluginIsNotOurs() throws Exception {
        startReady();
        Slash s = slash("link", "ABC123");
        when(s.event.isGuildCommand()).thenReturn(true);
        gateway.handleSlash(s.event);
        verify(s.event, never()).deferReply(true);
        verifyNoInteractions(listener);
        Slash global = slash("link", "ABC123");
        assertTrue(gateway.isOurLinkCommand(global.event));
    }

    @Test
    void otherSlashCommandsAreNotOurs() throws Exception {
        startReady();
        Slash s = slash("ping", null);
        gateway.handleSlash(s.event);
        verify(s.event, never()).deferReply(true);
        verifyNoInteractions(listener);
    }

    // ------------------------------------------------------------------------------------------- lookup/admin

    @Test
    void lookupUser() throws Exception {
        assertEquals(UserLookup.Status.INVALID_ID, gateway.lookupUser("123").get().status());
        assertEquals(UserLookup.Status.BOT_UNAVAILABLE, gateway.lookupUser(USER).get().status());
        startReady();
        User user = mock(User.class);
        when(user.getName()).thenReturn("alice");
        CacheRestAction<User> found = succeeding(CacheRestAction.class, user);
        doReturn(found).when(jda).retrieveUserById(anyLong());
        assertEquals(UserLookup.found("alice"), gateway.lookupUser(USER).get(5, TimeUnit.SECONDS));
        CacheRestAction<User> unknown = failing(CacheRestAction.class, FailuresTest.discordError(10013));
        doReturn(unknown).when(jda).retrieveUserById(anyLong());
        assertEquals(UserLookup.Status.UNKNOWN_USER, gateway.lookupUser(USER).get(5, TimeUnit.SECONDS).status());
    }

    @Test
    void synchronousLookupFailureReleasesItsPendingResult() throws Exception {
        startReady();
        when(jda.retrieveUserById(anyLong())).thenThrow(new IllegalStateException("shut down"));
        assertEquals(UserLookup.Status.ERROR, gateway.lookupUser(USER).get(2, TimeUnit.SECONDS).status());
        assertEquals(0, gateway.outstandingCount());
    }

    @Test
    void notifyAdminsSkipsInvalidIdsDedupesAndPostsToCachedChannel() throws Exception {
        startReady();
        dmChain(succeeding(MessageCreateAction.class, message(1L)));
        MessageChannel channel = mock(MessageChannel.class);
        MessageCreateAction post = succeeding(MessageCreateAction.class, message(2L));
        doReturn(post).when(channel).sendMessage(any(CharSequence.class));
        doReturn(channel).when(jda).getChannelById(eq(MessageChannel.class), eq(555555555555555555L));
        gateway.notifyAdmins(Arrays.asList("not-an-id", ADMIN, ADMIN, " <@" + ADMIN + "> "),
                "555555555555555555", "verified").get(5, TimeUnit.SECONDS);
        verify(jda, times(1)).retrieveUserById(Long.parseUnsignedLong(ADMIN));
        verify(channel).sendMessage("verified");
        verify(post).setAllowedMentions(Collections.<Message.MentionType>emptyList());
        assertTrue(records.stream().anyMatch(r -> r.getMessage().contains("skipping")));
    }

    @Test
    void notifyAdminsNeverFails() throws Exception {
        // bot not started: every part is BOT_UNAVAILABLE, logged, and the future still completes normally
        gateway.notifyAdmins(Collections.singletonList(ADMIN), "555555555555555555", "x").get(1, TimeUnit.SECONDS);
        startReady();
        CacheRestAction<User> down = failing(CacheRestAction.class, FailuresTest.discordError(50007));
        doReturn(down).when(jda).retrieveUserById(anyLong());
        // uncached channel: the internal RestActionImpl rejects the mock JDA; still completes normally
        gateway.notifyAdmins(Collections.singletonList(ADMIN), "555555555555555555", "x").get(5, TimeUnit.SECONDS);
        gateway.notifyAdmins(null, null, "x").get(1, TimeUnit.SECONDS);
        gateway.notifyAdmins(Collections.singletonList(ADMIN), "", "").get(1, TimeUnit.SECONDS);
        assertTrue(records.stream().anyMatch(r -> r.getMessage().contains("DMS_CLOSED")
                && r.getMessage().contains("admin " + ADMIN)));
        assertTrue(records.stream().anyMatch(r -> r.getMessage().contains("notification channel 555555555555555555")
                && r.getMessage().contains("ERROR")), "channel failure names the channel id");
    }

    /** A session resolved while its DM still waits in the pacer queue: final text, no buttons, not tracked. */
    @Test
    // FIX security-dm-flood-hit-and-run / discord-pacer-dead-jobs-and-burst: reverses B.md unit 4's decision (send the
    // final text of a request that ended while its DM waited in the queue). A dead job is now dropped without any
    // Discord call, so join/quit floods cannot spend pacer slots (and DM rate limits) on requests nobody can answer.
    void resolvedBeforeTheQueuedSendStartsIsDroppedWithoutADiscordCall() throws Exception {
        gateway = new JdaGateway(config(TOKEN), logger, (t, h, c, e, a, l) -> jda,
                () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()), 0L, 1);
        gateway.setListener(listener);
        startReady();
        // first send occupies the only slot until released
        User user = mock(User.class);
        PrivateChannel channel = mock(PrivateChannel.class);
        Held<User> first = new Held<>();
        CacheRestAction<User> holding = held(CacheRestAction.class, first);
        CacheRestAction<User> immediate = succeeding(CacheRestAction.class, user);
        doReturn(holding).doReturn(immediate).when(jda).retrieveUserById(anyLong());
        CacheRestAction<PrivateChannel> open = succeeding(CacheRestAction.class, channel);
        doReturn(open).when(user).openPrivateChannel();
        MessageCreateAction send = succeeding(MessageCreateAction.class, message(5L));
        doReturn(send).when(channel).sendMessage(any(CharSequence.class));

        CompletableFuture<DeliveryResult> a = gateway.sendDirectMessage(USER, "first");
        long until = System.currentTimeMillis() + 2000;
        while (first.success == null && System.currentTimeMillis() < until) {
            Thread.sleep(5);
        }
        CompletableFuture<DeliveryResult> b = gateway.sendApprovalRequest(USER, "queued", "Login?", "A", "D");
        gateway.resolveRequest("queued", "Expired").get(1, TimeUnit.SECONDS);
        assertTrue(gateway.tracker().get("queued").isTombstoned());
        first.success.accept(user); // frees the slot after the first send completes
        assertEquals(DeliveryResult.SENT, a.get(5, TimeUnit.SECONDS));
        assertEquals(DeliveryResult.SENT, b.get(5, TimeUnit.SECONDS), "completed (nothing left to report)");
        verify(jda, times(1)).retrieveUserById(anyLong()); // only the first send; the dead job made no Discord call
        verify(channel, never()).sendMessage("Expired");
        verify(channel, never()).sendMessage("Login?");
        verify(send, never()).setComponents(any(MessageTopLevelComponent.class));
        assertNull(gateway.tracker().get("queued"));
    }

    @Test
    void activityMapping() {
        assertEquals(net.dv8tion.jda.api.entities.Activity.ActivityType.WATCHING,
                JdaGateway.activity(config(TOKEN), logger).getType());
        GatewayConfig bad = new GatewayConfig(TOKEN, true, "dancing", "x", "d", "o", "b", "l", null);
        assertEquals(net.dv8tion.jda.api.entities.Activity.ActivityType.PLAYING,
                JdaGateway.activity(bad, logger).getType());
        GatewayConfig off = new GatewayConfig(TOKEN, false, "PLAYING", "x", "d", "o", "b", "l", null);
        assertNull(JdaGateway.activity(off, logger));
    }

    @Test
    void safeIdKeepsDigitsOnly() {
        assertEquals("12??", JdaGateway.safeId("12ab"));
        assertEquals(24, JdaGateway.safeId(String.join("", Collections.nCopies(50, "9"))).length());
    }

    @Test
    void factoryRunsOffTheCallerThread() throws Exception {
        AtomicReference<Thread> loginThread = new AtomicReference<>();
        JdaGateway g = new JdaGateway(config(TOKEN), logger, (t, h, c, e, a, l) -> {
            loginThread.set(Thread.currentThread());
            return jda;
        }, System::currentTimeMillis, 0L, 1);
        g.start();
        long until = System.currentTimeMillis() + 2000;
        while (loginThread.get() == null && System.currentTimeMillis() < until) {
            Thread.sleep(5);
        }
        assertTrue(loginThread.get().getName().startsWith("Discord2FA-Discord-Worker"));
        assertTrue(loginThread.get().isDaemon());
        g.stop();
    }

    // ------------------------------------------------------------------------------- hardening (spec A3)

    /** Privacy pass: the start-up line about bot.proxy never shows the proxy's address (often the owner's VPS). */
    @Test
    void theProxyLineNeverShowsTheProxyAddress() throws Exception {
        GatewayConfig withProxy = new GatewayConfig(TOKEN, true, "watching", "the server", "Link your account",
                "The code", "BUTTON-ERROR", "LINK-ERROR", "REQUEST-INVALID", Duration.ofSeconds(2), 250L, 3,
                new ProxyConfig(ProxyConfig.Type.HTTP, "198.51.100.4", 3128, "", ""));
        JdaGateway g = newGateway(withProxy);
        g.start();
        long until = System.currentTimeMillis() + 5000;
        while (!g.isReady() && System.currentTimeMillis() < until) {
            Thread.sleep(5);
        }
        assertTrue(records.stream().anyMatch(r -> r.getMessage() != null && r.getMessage().contains("bot-proxy")),
                records.toString());
        assertFalse(records.stream().anyMatch(r -> r.getMessage() != null && (r.getMessage().contains("198.51.100.4")
                || r.getMessage().contains("3128"))), "no proxy address in the log");
        g.stop();
    }

    /** FIX ux-config-docs-first-run-console: the console names the invite link and /discord2fa setup once. */
    @Test
    void readyLogNamesTheInviteUrlAndSetupOnce() throws Exception {
        SelfUser self = mock(SelfUser.class);
        when(self.getName()).thenReturn("TestBot");
        when(self.getApplicationIdLong()).thenReturn(823456789012345678L);
        when(jda.getSelfUser()).thenReturn(self);
        RestAction<?> upsert = mock(RestAction.class, RETURNS_SELF);
        doReturn(upsert).when(jda).upsertCommand(any(CommandData.class));
        CompletableFuture<Void> started = gateway.start();
        long until = System.currentTimeMillis() + 5000;
        while (!gateway.isReady() && System.currentTimeMillis() < until) {
            Thread.sleep(5);
        }
        ReadyEvent ready = mock(ReadyEvent.class);
        when(ready.getJDA()).thenReturn(jda);
        gateway.events().onReady(ready);
        started.get(2, TimeUnit.SECONDS);
        String url = GatewayStatus.inviteUrl("823456789012345678");
        java.util.function.Predicate<LogRecord> invite = r -> r.getLevel() == Level.INFO
                && r.getMessage().contains(url) && r.getMessage().contains("/discord2fa setup");
        assertEquals(1, records.stream().filter(invite).count(), records.toString());
        assertEquals(1, records.stream().filter(r -> r.getMessage().startsWith("Discord bot connected")).count(),
                "RUNTIME-FINDINGS 1 stays fixed: one connected line");
        gateway.events().onReady(ready); // a later login of the same gateway (retry) does not repeat it
        assertEquals(1, records.stream().filter(invite).count());
        gateway.stop();
    }

    @Test
    void statusFollowsLoginAndTheLinkCommandRegistration() throws Exception {
        JdaGateway noToken = new JdaGateway(config(""), logger, (t, h, c, e, a, l) -> jda, () -> 0L, 1L, 1);
        assertEquals(GatewayStatus.State.NO_TOKEN, noToken.status().state());
        assertEquals(GatewayStatus.State.CONNECTING, gateway.status().state(), "token set, not logged in yet");

        SelfUser self = mock(SelfUser.class);
        when(self.getName()).thenReturn("TestBot");
        when(self.getApplicationIdLong()).thenReturn(823456789012345678L);
        when(jda.getSelfUser()).thenReturn(self);
        RestAction<?> upsert = mock(RestAction.class, RETURNS_SELF);
        java.util.concurrent.atomic.AtomicReference<java.util.function.Consumer<Object>> ok =
                new java.util.concurrent.atomic.AtomicReference<>();
        doAnswer(inv -> {
            ok.set(inv.getArgument(0));
            return null;
        }).when(upsert).queue(any(), any());
        doReturn(upsert).when(jda).upsertCommand(any(CommandData.class));
        CompletableFuture<Void> started = gateway.start();
        long until = System.currentTimeMillis() + 5000;
        while (!gateway.isReady() && System.currentTimeMillis() < until) {
            Thread.sleep(5);
        }
        ReadyEvent ready = mock(ReadyEvent.class);
        when(ready.getJDA()).thenReturn(jda);
        gateway.events().onReady(ready);
        started.get(2, TimeUnit.SECONDS);
        GatewayStatus status = gateway.status();
        assertEquals(GatewayStatus.State.ONLINE, status.state());
        assertEquals("TestBot", status.botName());
        assertEquals("823456789012345678", status.applicationId());
        assertEquals(GatewayStatus.CommandState.PENDING, status.linkCommand());
        ok.get().accept(null);
        assertEquals(GatewayStatus.CommandState.REGISTERED, gateway.status().linkCommand());
        assertEquals("https://discord.com/oauth2/authorize?client_id=823456789012345678"
                + "&scope=bot%20applications.commands&permissions=0", GatewayStatus.inviteUrl(status.applicationId()));
        assertEquals("", GatewayStatus.inviteUrl("not-an-id"));
        gateway.stop();
        assertEquals(GatewayStatus.State.OFFLINE, gateway.status().state());
    }

    @Test
    void approvalDmsAreClassicMessagesNeverComponentsV2() throws Exception {
        startReady();
        MessageCreateAction send = succeeding(MessageCreateAction.class, message(42L));
        dmChain(send);
        assertEquals(DeliveryResult.SENT, gateway.sendApprovalRequest(USER, "sidv2", "Login?", "A", "D")
                .get(5, TimeUnit.SECONDS));
        verify(send).useComponentsV2(false);
        verify(send, never()).useComponentsV2(true);
        verify(send, never()).useComponentsV2();
    }

    @Test
    void noComponentsV2AnywhereInTheSources() throws Exception {
        java.nio.file.Path base = java.nio.file.Paths.get("src/main/java/io/github/eylexlive/discord2fa");
        try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.walk(base)) {
            for (java.nio.file.Path f : files.filter(p -> p.toString().endsWith(".java"))
                    .collect(java.util.stream.Collectors.toList())) {
                String src = new String(java.nio.file.Files.readAllBytes(f), java.nio.charset.StandardCharsets.UTF_8);
                assertFalse(src.contains("useComponentsV2(true)") || src.contains("useComponentsV2()")
                        || src.contains("IS_COMPONENTS_V2") || src.contains("setDefaultUseComponentsV2"), f.toString());
            }
        }
    }

    @Test
    void fallbackChannelPostRefusesBadInputAndAnOfflineBot() throws Exception {
        assertEquals(DeliveryResult.BOT_UNAVAILABLE, gateway.sendApprovalToChannel("923456789012345678", USER, "s",
                "text", "A", "D").get(2, TimeUnit.SECONDS));
        startReady();
        assertEquals(DeliveryResult.ERROR, gateway.sendApprovalToChannel("abc", USER, "s", "t", "A", "D").get());
        assertEquals(DeliveryResult.ERROR, gateway.sendApprovalToChannel("923456789012345678", "x", "s", "t", "A", "D").get());
        assertEquals(DeliveryResult.ERROR, gateway.sendApprovalToChannel("923456789012345678", USER, "", "t", "A", "D").get());
        String label81 = String.join("", Collections.nCopies(81, "l"));
        assertEquals(DeliveryResult.ERROR, gateway.sendApprovalToChannel("923456789012345678", USER, "s", "t", label81,
                "D").get());
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void rejectedRestQueueReleasesChannelTicketAndSearchResults() throws Exception {
        startReady();
        AtomicReference<DataObject> payload = new AtomicReference<>();
        // Simulate JDA shutting down between isReady() and queue(), without using any network.
        try (MockedConstruction<RestActionImpl> requests = mockConstruction(RestActionImpl.class,
                (action, context) -> {
                    if (context.arguments().get(2) instanceof DataObject) {
                        payload.set((DataObject) context.arguments().get(2));
                    }
                    when(action.deadline(anyLong())).thenReturn(action);
                    doThrow(new IllegalStateException("stopped")).when(action).queue(any(), any());
                })) {
            assertEquals(DeliveryResult.ERROR, gateway.sendApprovalToChannel("923456789012345678", USER, "sid",
                    "Login? @everyone <@" + OTHER + ">", "A", "D").get(2, TimeUnit.SECONDS));
            DataObject allowed = payload.get().getObject("allowed_mentions");
            assertTrue(allowed.getArray("parse").isEmpty());
            assertEquals(1, allowed.getArray("users").length());
            assertEquals(USER, allowed.getArray("users").getString(0));
            assertNull(gateway.channelTracker().get("sid"));
            assertEquals(0, gateway.outstandingCount());
            assertEquals(MemberSearch.Status.ERROR, gateway.searchMembers("alice", 5).get(2, TimeUnit.SECONDS).status());
            assertEquals(2, requests.constructed().size());
            assertEquals(0, gateway.outstandingCount());
        }
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void resolvingAChannelRequestWaitsForTheEditAndRemovesButtons() throws Exception {
        startReady();
        long ticket = gateway.channelTracker().begin("chan1", USER, 0L);
        gateway.channelTracker().sendSucceeded("chan1", ticket, 923456789012345678L, 77L);
        Held<Void> edit = new Held<>();
        try (MockedConstruction<RestActionImpl> requests = mockConstruction(RestActionImpl.class,
                (action, context) -> {
                    DataObject body = (DataObject) context.arguments().get(2);
                    assertEquals("Expired", body.getString("content"));
                    assertTrue(body.getArray("components").isEmpty());
                    assertTrue(body.getObject("allowed_mentions").getArray("parse").isEmpty());
                    doAnswer(inv -> {
                        edit.success = inv.getArgument(0);
                        return null;
                    }).when(action).queue(any(), any());
                })) {
            CompletableFuture<Void> done = gateway.resolveRequest("chan1", "Expired");
            assertFalse(done.isDone());
            edit.success.accept(null);
            done.get(2, TimeUnit.SECONDS);
            gateway.resolveRequest("chan1", "Expired").get(2, TimeUnit.SECONDS);
            assertEquals(1, requests.constructed().size());
            assertEquals(0, gateway.outstandingCount());
        }
    }

    @Test
    void aChannelRequestAcceptsClicksOnlyFromTheLinkedUser() throws Exception {
        startReady();
        long ticket = gateway.channelTracker().begin("chan1", USER, 0L);
        gateway.channelTracker().sendSucceeded("chan1", ticket, 923456789012345678L, 77L);
        Click stranger = click(ButtonIds.approve("chan1"), OTHER);
        gateway.handleButton(stranger.event);
        verifyNoInteractions(listener);
        verify(stranger.hook).sendMessage("REQUEST-INVALID");
        assertTrue(gateway.channelTracker().get("chan1").isTracked());

        when(listener.onButton(ButtonIds.Action.APPROVE, "chan1", USER)).thenReturn(ButtonResponse.accepted("Approved"));
        Click owner = click(ButtonIds.approve("chan1"), USER);
        when(owner.event.getMessageIdLong()).thenReturn(77L);
        gateway.handleButton(owner.event);
        verify(listener).onButton(ButtonIds.Action.APPROVE, "chan1", USER);
        verify(owner.hook).editOriginal("Approved");
        assertNull(gateway.channelTracker().get("chan1"), "accepted click forgets the channel request");
    }

    // --------------------------------------------------------------------- FIX discord-login-no-retry

    private JdaGateway retrying(java.util.function.IntFunction<JDA> attempt, AtomicInteger calls) {
        return new JdaGateway(config(TOKEN), logger, (t, h, c, e, a, l) -> {
            int n = calls.incrementAndGet();
            JDA result = attempt.apply(n);
            if (result == null) {
                throw new java.net.UnknownHostException("discord.com");
            }
            return result;
        }, System::currentTimeMillis, 0L, 1, 20L, 80L);
    }

    private static void waitFor(java.util.function.BooleanSupplier condition, long millis) throws InterruptedException {
        long until = System.currentTimeMillis() + millis;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < until) {
            Thread.sleep(5);
        }
    }

    @Test
    void aTransientLoginFailureIsRetriedWithBackOff() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        JdaGateway g = retrying(n -> n < 3 ? null : jda, calls);
        SelfUser self = mock(SelfUser.class);
        when(self.getName()).thenReturn("TestBot");
        when(jda.getSelfUser()).thenReturn(self);
        doReturn(mock(RestAction.class, RETURNS_SELF)).when(jda).upsertCommand(any(CommandData.class));
        CompletableFuture<Void> f = g.start();
        waitFor(() -> calls.get() >= 3 && g.isReady(), 3000);
        assertEquals(3, calls.get(), "two failures, then the third attempt logs in");
        assertTrue(g.isReady());
        assertTrue(f.isCompletedExceptionally(), "the start future reports the first failure (startGateway warns once)");
        ReadyEvent ready = mock(ReadyEvent.class);
        when(ready.getJDA()).thenReturn(jda);
        g.events().onReady(ready);
        assertTrue(g.status().state() == GatewayStatus.State.ONLINE, "status after the retry: " + g.status());
        long severe = records.stream().filter(r -> r.getLevel() == Level.SEVERE).count();
        assertEquals(1, severe, "one SEVERE line per failure series, not per attempt");
        assertTrue(records.stream().anyMatch(r -> String.valueOf(r.getMessage()).contains("retrying")));
        g.stop();
    }

    @Test
    void anInvalidTokenIsNotRetried() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        JdaGateway g = new JdaGateway(config(TOKEN), logger, (t, h, c, e, a, l) -> {
            calls.incrementAndGet();
            throw new net.dv8tion.jda.api.exceptions.InvalidTokenException();
        }, System::currentTimeMillis, 0L, 1, 20L, 80L);
        g.start();
        Thread.sleep(300);
        assertEquals(1, calls.get());
        assertEquals(GatewayStatus.State.OFFLINE, g.status().state());
        g.stop();
    }

    @Test
    void stopDuringTheBackOffEndsTheRetries() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        JdaGateway g = retrying(n -> null, calls);
        g.start();
        waitFor(() -> calls.get() >= 1, 2000);
        g.stop();
        int after = calls.get();
        Thread.sleep(300);
        assertEquals(after, calls.get(), "no attempt after stop()");
    }

    @Test
    void aSecondStartAddsNoAttempt() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        JdaGateway g = retrying(n -> null, calls);
        CompletableFuture<Void> first = g.start();
        assertTrue(first == g.start(), "same future");
        waitFor(() -> calls.get() >= 3, 3000);
        int seen = calls.get();
        assertTrue(seen >= 3, "still retrying: " + seen);
        g.stop();
    }

    @Test
    void theBackOffDoublesUpToItsCap() {
        assertEquals(20L, JdaGateway.backOff(1, 20L, 80L));
        assertEquals(40L, JdaGateway.backOff(2, 20L, 80L));
        assertEquals(80L, JdaGateway.backOff(3, 20L, 80L));
        assertEquals(80L, JdaGateway.backOff(40, 20L, 80L));
        assertEquals(5_000L, JdaGateway.backOff(1, JdaGateway.RETRY_INITIAL_MILLIS, JdaGateway.RETRY_MAX_MILLIS));
        assertEquals(300_000L, JdaGateway.backOff(30, JdaGateway.RETRY_INITIAL_MILLIS, JdaGateway.RETRY_MAX_MILLIS));
    }

    /** FIX discord-login-failure-double-severe: JDA's own shutdown event during a failed login adds no SEVERE line. */
    @Test
    void aShutdownEventDuringTheLoginIsNotLoggedTwice() throws Exception {
        AtomicReference<JdaGateway> self = new AtomicReference<>();
        JdaGateway g = new JdaGateway(config(TOKEN), logger, (t, h, c, e, a, l) -> {
            net.dv8tion.jda.api.events.session.ShutdownEvent shutdown =
                    mock(net.dv8tion.jda.api.events.session.ShutdownEvent.class);
            when(shutdown.getCode()).thenReturn(1000);
            self.get().events().onShutdown(shutdown); // what JDA's verifyToken -> shutdownNow fires
            throw new net.dv8tion.jda.api.exceptions.InvalidTokenException();
        }, System::currentTimeMillis, 0L, 1, 20L, 80L);
        self.set(g);
        g.start();
        Thread.sleep(200);
        assertEquals(1, records.stream().filter(r -> r.getLevel() == Level.SEVERE).count());
        g.stop();
    }
}

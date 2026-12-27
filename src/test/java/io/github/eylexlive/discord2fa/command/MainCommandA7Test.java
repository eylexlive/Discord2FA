package io.github.eylexlive.discord2fa.command;

import io.github.eylexlive.discord2fa.auth.AuthService;
import io.github.eylexlive.discord2fa.compat.ChatStyle;
import io.github.eylexlive.discord2fa.compat.Clickable;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import io.github.eylexlive.discord2fa.core.ChatWidth;
import io.github.eylexlive.discord2fa.core.LinkPolicy;
import io.github.eylexlive.discord2fa.core.MemberPick;
import io.github.eylexlive.discord2fa.discord.MemberSearch;
import io.github.eylexlive.discord2fa.discord.UserLookup;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A7.1 (name search, pick list, prompt), A7.3 (self-link rules), A7.5 (name case), conditional remove. */
class MainCommandA7Test {

    static final String ID1 = "100000000000000001";
    static final String ID2 = "100000000000000002";
    static final String ID3 = "100000000000000003";
    static final long OLD = 1L;

    static MemberSearch ok(MemberSearch.Member... members) {
        return new MemberSearch(MemberSearch.Status.OK, Arrays.asList(members), 2, "");
    }

    static MemberSearch.Member m(String id, String user, String global, String nick, String server) {
        return new MemberSearch.Member(id, user, global, nick, server, OLD, false);
    }

    static CommandHarness harness() {
        CommandHarness h = new CommandHarness();
        h.gateway.setReady(true);
        h.gateway.setStatus(new io.github.eylexlive.discord2fa.discord.GatewayStatus(
                io.github.eylexlive.discord2fa.discord.GatewayStatus.State.ONLINE, "TestBot", "1",
                io.github.eylexlive.discord2fa.discord.GatewayStatus.CommandState.REGISTERED));
        return h;
    }

    // ------------------------------------------------------------------ A7.1.3 prompt and code

    @Test
    void theBareFormPromptsAndNoLongerIssuesACode() {
        CommandHarness h = harness();
        Player a = h.player("Admin", true);
        Player t = h.player("Target", false);
        assertEquals(h.text(MessageKeys.ADMIN_ADD_PROMPT, "player", "Target"), h.run(a, "addToVerifyList", "Target"));
        assertFalse(h.links.pendingAdminFor(t.getUniqueId()).isPresent(), "no code from the bare form");
        ConsoleCommandSender c = h.console();
        assertEquals(h.text(MessageKeys.ADMIN_ADD_PROMPT, "player", "Target"), h.run(c, "add", "Target"),
                "console: the same command");
        assertEquals(h.text(MessageKeys.ADMIN_CODE_CONSOLE_REFUSED), h.run(c, "add", "Target", "code"),
                "link codes stay refused on the console");
        h.run(a, "add", "Target", "CODE");
        assertTrue(h.links.pendingAdminFor(t.getUniqueId()).isPresent(), "code (any case) issues a link code");
    }

    // ------------------------------------------------------------------ A7.1.2 search answers

    @Test
    void searchAnswersForBotOfflineTooShortNoServersAndNothingFound() {
        CommandHarness h = harness();
        Player a = h.player("Admin", true);
        h.player("Target", false);
        assertEquals(h.text(MessageKeys.ADMIN_SEARCH_TOO_SHORT), h.run(a, "add", "Target", "@a"));
        h.gateway.setReady(false);
        h.gateway.setStatus(new io.github.eylexlive.discord2fa.discord.GatewayStatus(
                io.github.eylexlive.discord2fa.discord.GatewayStatus.State.OFFLINE, "", "",
                io.github.eylexlive.discord2fa.discord.GatewayStatus.CommandState.NOT_STARTED));
        assertEquals(h.text(MessageKeys.ADMIN_SEARCH_BOT_OFFLINE, "player", "Target"), h.run(a, "add", "Target", "alice"));
        assertTrue(h.gateway.searches.isEmpty(), "nothing is sent while the bot is offline");

        CommandHarness h2 = harness();
        Player a2 = h2.player("Admin", true);
        h2.player("Target", false);
        h2.gateway.setSearchResult(MemberSearch.of(MemberSearch.Status.NO_SERVERS, "none"));
        List<String> out = h2.run(a2, "add", "Target", "alice");
        assertEquals(h2.text(MessageKeys.ADMIN_SEARCH_NO_SERVERS), out.subList(1, out.size()));
        h2.clock.advance(java.time.Duration.ofSeconds(5));
        h2.gateway.setSearchResult(ok());
        out = h2.run(a2, "add", "Target", "alice");
        assertEquals(h2.text(MessageKeys.ADMIN_SEARCH_NONE, "query", "alice", "player", "Target"),
                out.subList(1, out.size()));
        h2.clock.advance(java.time.Duration.ofSeconds(5));
        h2.gateway.setSearchResult(MemberSearch.of(MemberSearch.Status.SLOW, "timeout"));
        out = h2.run(a2, "add", "Target", "alice");
        assertEquals(h2.text(MessageKeys.ADMIN_SEARCH_SLOW), out.subList(1, out.size()));
    }

    @Test
    void searchesAreThrottledPerAdmin() {
        CommandHarness h = harness();
        Player a = h.player("Admin", true);
        Player b = h.player("Other", true);
        h.player("Target", false);
        h.gateway.setSearchResult(ok());
        h.run(a, "add", "Target", "alice");
        assertEquals(h.text(MessageKeys.ADMIN_SEARCH_THROTTLED), h.run(a, "add", "Target", "alice"));
        assertFalse(h.run(b, "add", "Target", "alice").equals(h.text(MessageKeys.ADMIN_SEARCH_THROTTLED)),
                "another admin is not throttled");
        h.clock.advance(java.time.Duration.ofSeconds(4));
        assertFalse(h.run(a, "add", "Target", "alice").equals(h.text(MessageKeys.ADMIN_SEARCH_THROTTLED)));
    }

    @Test
    void anExactUsernameLinksAtOnceAsWithAnId() {
        CommandHarness h = harness();
        Player a = h.player("Admin", true);
        Player t = h.player("Target", false);
        h.gateway.setSearchResult(ok(m(ID1, "alice", "Alice", null, "S"), m(ID2, "alice2", null, null, "S")));
        h.gateway.setLookupResult(UserLookup.found("alice"));
        UUID tid = t.getUniqueId();
        when(h.auth.link(tid, "Target", ID1)).thenReturn(CompletableFuture.completedFuture(
                PlayerRecord.linked(tid, "Target", ID1)));
        List<String> out = h.run(a, "add", "Target", "@Alice");
        assertEquals(Arrays.asList("Alice"), h.gateway.searches, "the @ is not sent (case as typed)");
        verify(h.auth).adminLink(eq(tid), eq("Target"), eq(ID1), eq("alice"), any());
        assertTrue(out.containsAll(h.text(MessageKeys.ADMIN_ADD_SUCCESS, "player", "Target", "discord_name", "alice",
                "discord", ID1)), out.toString());
    }

    @Test
    void aMultiWordDisplayNameIsOneQuery() {
        CommandHarness h = harness();
        Player a = h.player("Admin", true);
        h.player("Target", false);
        h.gateway.setSearchResult(ok());
        h.run(a, "add", "Target", "Big", "Boss");
        assertEquals(Arrays.asList("Big Boss"), h.gateway.searches);
    }

    // ------------------------------------------------------------------ A7.1.2 pick list

    @Test
    void thePickListOnTheConsoleShowsIdsAndSelectWorksOnlyWhileLive() {
        CommandHarness h = harness();
        ConsoleCommandSender c = h.console();
        Player t = h.player("Target", false);
        h.gateway.setSearchResult(ok(
                m(ID1, "staffer", "Staff", null, "Main"),
                m(ID2, "mallory", null, "staffer", "Main"),
                new MemberSearch.Member(ID3, "stafferbot", null, null, "Main", OLD, true)));
        List<String> out = h.run(c, "add", "Target", "staff");
        Messages msg = h.messages.get();
        assertEquals(h.text(MessageKeys.ADMIN_SEARCHING, "query", "staff"), out.subList(0, 1));
        assertEquals(h.text(MessageKeys.ADMIN_PICK_HEADER, "player", "Target", "count", "2").get(0), out.get(1));
        assertTrue(out.get(2).contains("@staffer") && out.get(2).contains(ID1), out.get(2));
        assertTrue(out.get(3).contains("@mallory") && out.get(3).contains(ID2), out.get(3));
        assertTrue(out.get(3).contains(msg.get(MessageKeys.ADMIN_PICK_TAG_NAME_ONLY).trim()),
                "matched by nickname only: marked");
        assertFalse(String.join("\n", out).contains(ID3), "bots are never offered");
        assertEquals(h.text(MessageKeys.ADMIN_PICK_FOOTER_PLAIN, "player", "Target").get(0), out.get(4));
        assertEquals(5, out.size());

        UUID tid = t.getUniqueId();
        when(h.auth.link(tid, "Target", ID2)).thenReturn(CompletableFuture.completedFuture(
                PlayerRecord.linked(tid, "Target", ID2)));
        h.gateway.setLookupResult(UserLookup.found("mallory"));
        assertEquals(h.text(MessageKeys.ADMIN_PICK_EXPIRED), h.run(c, "add", "Other", ID2, "pick"),
                "a list for another player");
        assertEquals(h.text(MessageKeys.ADMIN_PICK_EXPIRED), h.run(c, "add", "Target", ID3, "pick"),
                "a member that was not shown");
        h.clock.advance(java.time.Duration.ofSeconds(30));
        out = h.run(c, "add", "Target", ID2, "pick");
        verify(h.auth).adminLink(eq(tid), eq("Target"), eq(ID2), eq("mallory"), any());
        assertTrue(out.containsAll(h.text(MessageKeys.ADMIN_ADD_SUCCESS, "player", "Target", "discord_name",
                "mallory", "discord", ID2)), out.toString());
        assertEquals(h.text(MessageKeys.ADMIN_PICK_EXPIRED), h.run(c, "add", "Target", ID2, "pick"), "used once");
    }

    @Test
    void aPickListExpiresAfterAMinute() {
        CommandHarness h = harness();
        Player a = h.player("Admin", true);
        h.player("Target", false);
        h.gateway.setSearchResult(ok(m(ID1, "staffer", null, null, "Main"), m(ID2, "staff2", null, null, "Main")));
        h.run(a, "add", "Target", "staff");
        h.clock.advance(java.time.Duration.ofSeconds(61));
        assertEquals(h.text(MessageKeys.ADMIN_PICK_EXPIRED), h.run(a, "add", "Target", ID1, "pick"));
        verify(h.auth, never()).adminLink(any(), anyString(), anyString(), any(), any());
    }

    @Test
    void hostileNamesNeverAddColoursLinesOrCommandsToThePickList() {
        CommandHarness h = harness();
        ConsoleCommandSender c = h.console();
        h.player("Target", false);
        h.gateway.setSearchResult(ok(
                m(ID1, "evil", "§a§lFAKE /discord2fa removeFromVerifyList Admin", "x\n[Select]\n%player%",
                        "Main§r /auth")));
        List<String> out = h.run(c, "add", "Target", "ev");
        assertEquals(4, out.size(), "searching, header, one line, footer: no line from a name: " + out);
        String line = out.get(2);
        assertFalse(line.contains("/discord2fa") || line.contains("/auth"), line);
        assertFalse(line.contains("\n") || line.contains("%player%"), line);
        assertTrue(line.contains("x[Select]?player?") && !line.contains("§a§l"), "the nickname, cleaned: " + line);
        assertTrue(line.contains("@evil"), line);
    }

    @Test
    void pickLinesWithRealisticLongNamesFitTheChatWithTheSelectButton() {
        Messages m = CommandHarness.messages("en");
        int button = ChatWidth.of(" " + ChatStyle.buttonText(m, MessageKeys.BUTTON_SELECT));
        String[][] names = {
                {"abcdefghijklmnopqrstuvwxyz012345", "WWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWW", "My Very Long Discord Server Name!!"},
                {"wwwwwwwwwwwwwwwwwwwwwwwwwwwwwwww", "中文名字中文名字中文名字", "Сервер"},
                {"al", "A", "S"}};
        for (String[] n : names) {
            for (boolean newMember : new boolean[] {false, true}) {
                MemberSearch.Member mem = new MemberSearch.Member(ID1, n[0], n[1], null, n[2],
                        newMember ? System.currentTimeMillis() : OLD, false);
                MemberPick.Candidate cand = MemberPick.rank(Arrays.asList(mem), "zz", System.currentTimeMillis())
                        .shown().get(0);
                String line = MainCommand.pickLine(m, cand, true, ChatWidth.CHAT - button, false);
                int w = ChatWidth.of(line) + button;
                assertTrue(w <= ChatWidth.CHAT, w + " px: " + line);
            }
        }
        // the prompt, the footer and the "nothing found" lines with their button
        int link = ChatWidth.of(" " + ChatStyle.buttonText(m, MessageKeys.BUTTON_LINK_CODE));
        assertTrue(ChatWidth.of(m.get(MessageKeys.ADMIN_ADD_PROMPT_CLICK)) + link <= ChatWidth.CHAT);
        assertTrue(ChatWidth.of(m.get(MessageKeys.ADMIN_PICK_FOOTER)) + link <= ChatWidth.CHAT);
        int undo = ChatWidth.of(" " + ChatStyle.buttonText(m, MessageKeys.BUTTON_UNDO));
        for (String key : new String[] {MessageKeys.ADMIN_ANNOUNCE_SELF_LINK, MessageKeys.ADMIN_ANNOUNCE_CODE_LINK,
                MessageKeys.ADMIN_ANNOUNCE_LINK}) {
            List<String> lines = m.lines(key, "player", "Sixteen_Chars_Nm", "admin", "Sixteen_Chars_Nm",
                    "discord_name", "abcdefghijklmnopqrstuvwxyz012345");
            for (int i = 0; i < lines.size(); i++) {
                int w = ChatWidth.of(lines.get(i)) + (i == lines.size() - 1 ? undo : 0);
                assertTrue(w <= ChatWidth.CHAT, key + " " + w + " px: " + lines.get(i));
            }
        }
        int add = ChatWidth.of(" " + ChatStyle.buttonText(m, MessageKeys.BUTTON_ADD));
        assertTrue(ChatWidth.of(m.get(MessageKeys.ADMIN_ANNOUNCE_WAITING, "player", "Sixteen_Chars_Nm")) + add
                <= ChatWidth.CHAT);
        List<String> nameCase = m.lines(MessageKeys.ADMIN_NAME_CASE, "player", "Sixteen_Chars_Nm", "text",
                "sixteen_chars_nm");
        assertTrue(ChatWidth.of(nameCase.get(nameCase.size() - 1)) + ChatWidth.of(" " + ChatStyle.buttonTextOf(m,
                m.get(MessageKeys.BUTTON_USE_NAME, "text", "sixteen_chars_nm"))) <= ChatWidth.CHAT);
        List<String> none = m.lines(MessageKeys.ADMIN_SEARCH_NONE, "query", "abcdefghijklmnopqrstuvwxyz012345");
        assertTrue(ChatWidth.of(none.get(none.size() - 1)) + link <= ChatWidth.CHAT);
    }

    @Test
    void longDiscordNamesKeepTheFullIdAndUndoTogetherWithoutChangingPlainOutput() {
        Messages m = CommandHarness.messages("en");
        String player = "Sixteen_Chars_Nm";
        String name = "wwwwwwwwwwwwwwwwwwwwwwwwwwwwwwww";
        String id = "12345678901234567890";
        Clickable.Part undo = AuthService.undoButton(m, player, id);
        List<String> plain = m.lines(MessageKeys.ADMIN_LINKED, "discord_name", name, "text", " (" + id + ")");
        assertEquals(plain, MainCommand.linkedLines(m, name, id, null), "console and non-clickable chat");
        List<String> lines = MainCommand.linkedLines(m, name, id, undo);
        assertEquals(2, lines.size());
        assertEquals(ChatColor.stripColor(plain.get(0)), ChatColor.stripColor(String.join(" ", lines)));
        assertEquals(ChatColor.WHITE + "(" + id + ")", lines.get(1));
        assertTrue(ChatWidth.of(lines.get(0)) <= ChatWidth.CHAT);
        assertTrue(ChatWidth.of(lines.get(1)) + ChatWidth.of(" " + undo.text()) <= ChatWidth.CHAT);
        assertEquals("suggest", undo.clickKind());
        assertEquals("/discord2fa remove " + player + " " + id, undo.clickValue());

        List<String> shortName = MainCommand.linkedLines(m, "alice", ID1, undo);
        assertEquals(m.lines(MessageKeys.ADMIN_LINKED, "discord_name", "alice", "text", " (" + ID1 + ")"), shortName);
        assertTrue(ChatWidth.of(shortName.get(0)) + ChatWidth.of(" " + undo.text()) <= ChatWidth.CHAT);
        assertEquals(m.lines(MessageKeys.ADMIN_LINKED, "discord_name", id, "text", ""),
                MainCommand.linkedLines(m, id, id, undo), "ID-only lookup");
    }

    @Test
    void customLinkedMessageKeepsItsLayoutAndCanStillBeDisabled() {
        String name = "wwwwwwwwwwwwwwwwwwwwwwwwwwwwwwww";
        Clickable.Part undo = AuthService.undoButton(CommandHarness.messages("en"), "Target", ID1);
        for (String template : Arrays.asList("", "Account %discord_name%", "%text% = %discord_name%",
                "Line one%nl%Linked @%discord_name%%text%", "Account @%discord_name%%text% confirmed")) {
            Messages custom = new Messages("en", Collections.singletonMap(MessageKeys.ADMIN_LINKED, template));
            assertEquals(custom.lines(MessageKeys.ADMIN_LINKED, "discord_name", name, "text", " (" + ID1 + ")"),
                    MainCommand.linkedLines(custom, name, ID1, undo), template);
        }
    }

    @Test
    void selectRunsTheIdFormOfExactlyItsMemberAndUndoSuggestsTheConditionalRemove() {
        Messages m = CommandHarness.messages("en");
        List<MemberPick.Candidate> shown = MemberPick.rank(Arrays.asList(m(ID1, "staffer", null, null, "S"),
                m(ID2, "staff2", null, null, "S")), "staff", System.currentTimeMillis()).shown();
        for (MemberPick.Candidate c : shown) {
            io.github.eylexlive.discord2fa.compat.Clickable.Part select = MainCommand.selectButton(m, "Target", c);
            assertEquals("run", select.clickKind());
            assertEquals("/discord2fa add Target " + c.userId() + " pick", select.clickValue(), c.username());
        }
        io.github.eylexlive.discord2fa.compat.Clickable.Part undo = AuthService.undoButton(m, "Target", ID1);
        assertEquals("suggest", undo.clickKind());
        assertEquals("/discord2fa remove Target " + ID1, undo.clickValue());
        io.github.eylexlive.discord2fa.compat.Clickable.Part code = MainCommand.linkCodeButton(m, "Target");
        assertEquals("/discord2fa add Target code", code.clickValue());
    }

    @Test
    void theAdminHearsWhatALinkReplacedAndWhomElseTheAccountApproves() {
        CommandHarness h = harness();
        Player a = h.player("Admin", true);
        Player t = h.player("Target", false);
        h.gateway.setLookupResult(UserLookup.found("alice"));
        UUID tid = t.getUniqueId();
        AuthService.AdminLinkResult result = new AuthService.AdminLinkResult(null, new AuthService.LinkOutcome(
                PlayerRecord.linked(tid, "Target", ID1), ID2, "oldname", Arrays.asList("Alt", "Other")));
        when(h.auth.adminLink(eq(tid), eq("Target"), eq(ID1), eq("alice"), any()))
                .thenReturn(CompletableFuture.completedFuture(result));
        List<String> out = h.run(a, "add", "Target", ID1);
        assertTrue(out.containsAll(h.text(MessageKeys.ADMIN_LINKED_REPLACED, "discord_name", "oldname")), out.toString());
        assertTrue(out.containsAll(h.text(MessageKeys.ADMIN_LINKED_OTHERS, "list", "Alt, Other")), out.toString());
    }

    // ------------------------------------------------------------------ A7.3 self-link

    @Test
    void aRequiredPlayerCannotLinkThemselvesAndTheDiscordSrvWindowIsClosed() {
        CommandHarness h = harness();
        Player staff = h.player("Staff", false);
        when(staff.hasPermission(MainCommand.PERMISSION_REQUIRED)).thenReturn(true);
        h.records.put(staff.getUniqueId(), null, null);
        assertEquals(h.text(MessageKeys.LINK_REQUIRED_STAFF), h.run(staff, "enable"));
        assertFalse(h.links.pendingFor(staff.getUniqueId()).isPresent());

        LinkPolicy.setForTests(false, true); // decision point (a) flipped: the pre-A7 self-enrolment
        try {
            List<String> out = h.run(staff, "enable");
            assertTrue(h.links.pendingFor(staff.getUniqueId()).isPresent(), out.toString());
        } finally {
            LinkPolicy.setForTests(true, true);
        }

        Player p = h.player("Pat", false);
        h.records.put(p.getUniqueId(), null, null);
        when(h.auth.selfLinkBlock(p.getUniqueId())).thenReturn("the DiscordSRV link could not be checked");
        assertEquals(h.text(MessageKeys.LINK_DISCORDSRV_UNCHECKED), h.run(p, "enable"));
        Player q = h.player("Quinn", false);
        h.records.put(q.getUniqueId(), null, ID1);
        when(h.auth.selfLinkBlock(q.getUniqueId())).thenReturn("the player's link comes from DiscordSRV");
        assertEquals(h.text(MessageKeys.LINK_EXTERNAL_ACTIVE), h.run(q, "enable"));
        assertFalse(h.links.pendingFor(p.getUniqueId()).isPresent());
        assertFalse(h.links.pendingFor(q.getUniqueId()).isPresent());
    }

    // ------------------------------------------------------------------ [Undo] / conditional remove

    @Test
    void aLateUndoNeverRemovesANewerLink() {
        CommandHarness h = harness();
        Player a = h.player("Admin", true);
        Player t = h.player("Target", false);
        when(h.auth.adminUnlink(eq(t.getUniqueId()), any(), eq(ID1), any())).thenReturn(CompletableFuture
                .completedFuture(new Object[] {AuthService.UnlinkResult.OTHER_ACCOUNT, ID2}));
        assertEquals(h.text(MessageKeys.ADMIN_UNLINK_OTHER, "player", "Target"),
                h.run(a, "removeFromVerifyList", "Target", ID1));
        verify(h.auth, never()).unlink(any());
    }

    // ------------------------------------------------------------------ A7.5 name case

    @Test
    void aKnownSpellingInAnotherCaseIsOfferedInsteadOfANewAccount() {
        CommandHarness h = harness();
        ConsoleCommandSender c = h.console();
        OfflinePlayer typed = mock(OfflinePlayer.class);
        when(typed.hasPlayedBefore()).thenReturn(false);
        when(typed.getUniqueId()).thenReturn(UUID.nameUUIDFromBytes("OfflinePlayer:Steve".getBytes()));
        when(h.server.getOfflinePlayer("Steve")).thenReturn(typed);
        when(h.server.getOnlineMode()).thenReturn(false);
        OfflinePlayer known = mock(OfflinePlayer.class);
        when(known.getName()).thenReturn("steve");
        when(known.hasPlayedBefore()).thenReturn(true);
        when(h.server.getOfflinePlayers()).thenReturn(new OfflinePlayer[] {known});
        List<String> out = h.run(c, "add", "Steve", ID1);
        assertEquals(h.text(MessageKeys.ADMIN_NAME_CASE, "player", "Steve", "text", "steve"), out);
        verify(h.auth, never()).adminLink(any(), anyString(), anyString(), any(), any());
        out = h.run(c, "add", "Steve", "code");
        assertEquals(h.text(MessageKeys.ADMIN_CODE_CONSOLE_REFUSED), out, "console refused before any lookup");

        // no other spelling: the A5 "exactly this spelling" notice stays
        when(h.server.getOfflinePlayers()).thenReturn(new OfflinePlayer[0]);
        h.gateway.setLookupResult(UserLookup.found("alice"));
        UUID sid = UUID.nameUUIDFromBytes("OfflinePlayer:Steve".getBytes());
        when(h.auth.link(sid, "Steve", ID1)).thenReturn(CompletableFuture.completedFuture(
                PlayerRecord.linked(sid, "Steve", ID1)));
        out = h.run(c, "add", "Steve", ID1);
        assertTrue(out.containsAll(h.text(MessageKeys.ADMIN_ADD_NEVER_JOINED_OFFLINE, "player", "Steve")), out.toString());
    }

    /** 24 Nov: "has never joined" once per sender and name, not before every search and again on the pick. */
    @Test
    void theNeverJoinedNoticeIsNotRepeatedForTheSameSenderAndName() {
        CommandHarness h = harness();
        Player a = h.player("Admin", true);
        Player b = h.player("Other", true);
        when(h.server.getOnlineMode()).thenReturn(false);
        when(h.server.getOfflinePlayers()).thenReturn(new OfflinePlayer[0]);
        for (String n : new String[] {"Ghost", "ghost"}) {
            OfflinePlayer fresh = mock(OfflinePlayer.class);
            when(fresh.hasPlayedBefore()).thenReturn(false);
            when(fresh.getUniqueId()).thenReturn(UUID.nameUUIDFromBytes(("OfflinePlayer:" + n).getBytes()));
            when(h.server.getOfflinePlayer(n)).thenReturn(fresh);
        }
        h.gateway.setSearchResult(ok());
        List<String> notice = h.text(MessageKeys.ADMIN_ADD_NEVER_JOINED_OFFLINE, "player", "Ghost");
        assertTrue(h.run(a, "add", "Ghost", "alice").containsAll(notice), "the first time it is said");
        h.clock.advance(java.time.Duration.ofSeconds(5));
        assertFalse(h.run(a, "add", "Ghost", "alic").containsAll(notice), "not again for the next search");
        assertTrue(h.run(b, "add", "Ghost", "alice").containsAll(notice), "another admin has not heard it");
        h.clock.advance(java.time.Duration.ofSeconds(5));
        assertTrue(h.run(a, "add", "ghost", "alice").containsAll(h.text(MessageKeys.ADMIN_ADD_NEVER_JOINED_OFFLINE,
                "player", "ghost")), "another spelling is another account");
        h.clock.advance(java.time.Duration.ofMinutes(6));
        assertTrue(h.run(a, "add", "Ghost", "alice").containsAll(notice), "after a while it is said again");
    }

    // ------------------------------------------------------------------ setup self-test (A7.1 live check)

    @Test
    void setupReportsTheMemberSearch() {
        CommandHarness h = harness();
        ConsoleCommandSender c = h.console();
        h.gateway.setSearchResult(ok(new MemberSearch.Member(ID3, "testbot", null, null, "Main", OLD, true)));
        List<String> out = h.run(c, "setup");
        assertTrue(out.containsAll(h.text(MessageKeys.SETUP_SEARCH_OK, "count", "2", "total", "1")), out.toString());
        assertEquals(Arrays.asList("TestBot"), h.gateway.searches, "the bot searches its own name");
        h.gateway.setSearchResult(MemberSearch.of(MemberSearch.Status.ERROR, "Discord error 50001 (Missing Access)"));
        out = h.run(c, "setup");
        assertTrue(out.containsAll(h.text(MessageKeys.SETUP_SEARCH_FAILED, "reason",
                "error: Discord error 50001 (Missing Access)")), out.toString());
        h.gateway.setReady(false);
        h.gateway.setStatus(new io.github.eylexlive.discord2fa.discord.GatewayStatus(
                io.github.eylexlive.discord2fa.discord.GatewayStatus.State.OFFLINE, "", "",
                io.github.eylexlive.discord2fa.discord.GatewayStatus.CommandState.NOT_STARTED));
        out = h.run(c, "setup");
        assertTrue(out.containsAll(h.text(MessageKeys.SETUP_SEARCH_SKIPPED)), out.toString());
        List<String> none = new ArrayList<>();
        assertTrue(none.isEmpty());
    }
}

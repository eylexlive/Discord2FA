package io.github.eylexlive.discord2fa.core;

import io.github.eylexlive.discord2fa.discord.MemberSearch;
import org.bukkit.map.MinecraftFont;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A7.1.2: query rules, ranking, the exact-username rule, sanitising, widths. */
class MemberPickTest {

    static final long NOW = 1_800_000_000_000L;
    static final long OLD = NOW - 400L * 24 * 3600 * 1000;

    static MemberSearch.Member m(String id, String user, String global, String nick, String server, long joined,
                                 boolean bot) {
        return new MemberSearch.Member(id, user, global, nick, server, joined, bot);
    }

    @Test
    void queryIgnoresALeadingAtAndNeedsTwoCharacters() {
        assertEquals("alice", MemberPick.query("@alice"));
        assertEquals("alice", MemberPick.query("  @ alice "));
        assertEquals("Al", MemberPick.query("Al"));
        assertNull(MemberPick.query("@a"));
        assertNull(MemberPick.query("a"));
        assertNull(MemberPick.query(""));
        assertNull(MemberPick.query(null));
        assertNull(MemberPick.query("ab\ncd"), "control characters");
        assertNull(MemberPick.query("ab§cd"));
        assertNull(MemberPick.query("123456789012345678901234567890123"), "longer than 32");
    }

    @Test
    void anExactUsernameLinksDirectlyWhateverTheCaseAndOnlyThat() {
        List<MemberSearch.Member> found = Arrays.asList(
                m("100000000000000001", "alice", "Alice", null, "S", OLD, false),
                m("100000000000000002", "alice2", "Alice Two", null, "S", OLD, false),
                m("100000000000000003", "bob", null, "alice", "S", OLD, false));
        MemberPick.Result r = MemberPick.rank(found, MemberPick.query("@ALICE"), NOW);
        assertEquals("100000000000000001", r.exact().userId());
        assertEquals(MemberPick.Match.EXACT_USERNAME, r.shown().get(0).match());
        assertEquals(MemberPick.Match.USERNAME_PREFIX, r.shown().get(1).match());
        assertEquals(MemberPick.Match.NAME_ONLY, r.shown().get(2).match(), "a nickname equal to the text is NOT exact");
    }

    @Test
    void aNicknameOrDisplayNameEqualToTheTextNeverLinksDirectly() {
        List<MemberSearch.Member> found = Arrays.asList(
                m("100000000000000003", "mallory", "Staffer", "staffer", "S", NOW - 3600_000L, false));
        MemberPick.Result r = MemberPick.rank(found, "staffer", NOW);
        assertNull(r.exact(), "impersonation by nickname must go through the list");
        assertEquals(1, r.shown().size());
        assertEquals(MemberPick.Match.NAME_ONLY, r.shown().get(0).match());
        assertTrue(r.shown().get(0).newMember(), "joined an hour ago");
    }

    @Test
    void orderIsExactThenUsernamePrefixThenNameOnlyEachByUsername() {
        List<MemberSearch.Member> found = Arrays.asList(
                m("100000000000000005", "zed", null, "jo", "S", OLD, false),
                m("100000000000000004", "jor", null, null, "S", OLD, false),
                m("100000000000000003", "joa", null, null, "S", OLD, false),
                m("100000000000000002", "jo", null, null, "S", OLD, false),
                m("100000000000000001", "abc", "Jo", null, "S", OLD, false));
        MemberPick.Result r = MemberPick.rank(found, "jo", NOW);
        StringBuilder order = new StringBuilder();
        for (MemberPick.Candidate c : r.shown()) {
            order.append(c.username()).append(' ');
        }
        assertEquals("jo joa jor abc zed ", order.toString());
    }

    @Test
    void botsAreDroppedAndDuplicatesAcrossServersAreOneCandidate() {
        List<MemberSearch.Member> found = Arrays.asList(
                m("100000000000000001", "alice", null, "Ally", "Server A", NOW - 3600_000L, false),
                m("100000000000000001", "alice", null, null, "Server B", OLD, false),
                m("100000000000000009", "alicebot", null, null, "Server A", OLD, true));
        MemberPick.Result r = MemberPick.rank(found, "ali", NOW);
        assertEquals(1, r.total());
        MemberPick.Candidate c = r.shown().get(0);
        assertEquals(Arrays.asList("Server A", "Server B"), c.servers());
        assertFalse(c.newMember(), "old in one server = not a new account");
        assertEquals("Ally", c.displayName(), "the nickname wins over the display name");
    }

    @Test
    void atMostEightAreShownAndTheTotalIsKept() {
        MemberSearch.Member[] many = new MemberSearch.Member[12];
        for (int i = 0; i < many.length; i++) {
            many[i] = m(String.valueOf(100000000000000010L + i), "user" + (char) ('a' + i), null, null, "S", OLD, false);
        }
        MemberPick.Result r = MemberPick.rank(Arrays.asList(many), "user", NOW);
        assertEquals(MemberPick.MAX_LIST, r.shown().size());
        assertEquals(12, r.total());
        assertNull(r.exact());
    }

    @Test
    void hostileUsernamesAreReducedToTheDiscordCharacterSet() {
        List<MemberSearch.Member> found = Arrays.asList(
                m("100000000000000001", "Ev§cil/discord2fa\n[Select]", null, null, "S", OLD, false));
        MemberPick.Candidate c = MemberPick.rank(found, "ev", NOW).shown().get(0);
        assertEquals("evcildiscord2faselect", c.username());
    }

    // ------------------------------------------------------------------ SafeText / ChatWidth

    @Test
    void cleanRemovesColoursControlsAndNeutralisesCommandsAndPlaceholders() {
        assertEquals("a b", SafeText.clean("  a \n\t b  "));
        assertEquals("red", SafeText.clean("§cred"));
        assertEquals("|discord2fa removeFromVerifyList Admin", SafeText.clean("/discord2fa removeFromVerifyList Admin"));
        assertEquals("?player?", SafeText.clean("%player%"));
        assertEquals("ab", SafeText.clean("a​b"), "zero width");
        assertEquals("ab", SafeText.clean("a‮b"), "bidi override");
        assertEquals("ab", SafeText.clean("ab"), "private use (internal markers)");
        assertEquals("[Select]", SafeText.clean("[Select]"), "brackets stay plain text");
        assertEquals("", SafeText.clean(null));
    }

    @Test
    void fitCutsByPixelWidthWithAnEllipsis() {
        String longName = "WWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWW";
        String cut = SafeText.fit(longName, 60);
        assertTrue(cut.endsWith(SafeText.ELLIPSIS), cut);
        assertTrue(ChatWidth.of(cut) <= 60, cut + " " + ChatWidth.of(cut));
        assertEquals("short", SafeText.fit("short", 60));
        String cjk = "中文名字中文名字中文";
        assertTrue(ChatWidth.of(SafeText.fit(cjk, 40)) <= 40);
        String bold = SafeText.fitBold(longName, 60);
        assertTrue(ChatWidth.of(bold, true) <= 60);
    }

    @Test
    void chatWidthAgreesWithTheMinecraftFontForPrintableAscii() {
        for (char c = 32; c <= 126; c++) {
            MinecraftFont.CharacterSprite sprite = MinecraftFont.Font.getChar(c);
            // the chat's space is 4 and the map font has no backquote (3), as HelpWidthTest
            int expected = c == ' ' ? 4 : c == '`' ? 3 : sprite.getWidth() + 1;
            assertEquals(expected, ChatWidth.advance(c), "advance of '" + c + "'");
        }
        assertEquals(7 + 5, ChatWidth.of("§l- "), "bold adds one pixel");
        assertEquals(6, ChatWidth.of("§l§6a"), "a colour ends bold");
        assertEquals(ChatWidth.OTHER, ChatWidth.of("é"));
    }
}

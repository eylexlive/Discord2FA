package io.github.eylexlive.discord2fa.config;

import io.github.eylexlive.discord2fa.core.Java8;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link YamlText}: comment-preserving insertion of missing keys and in-place value replacement. */
class YamlTextTest {

    private static String resource(String name) throws Exception {
        try (InputStream in = YamlTextTest.class.getClassLoader().getResourceAsStream(name)) {
            return YamlFiles.readText(in);
        }
    }

    private static int comments(String text) {
        int n = 0;
        for (String l : text.split("\r\n|\n|\r")) {
            if (l.trim().startsWith("#")) {
                n++;
            }
        }
        return n;
    }

    /** Merges and checks the result: user values kept, every bundled leaf present, returns the merged text. */
    private static String mergeAndCheck(String user, String bundled) throws Exception {
        YamlConfiguration u = YamlFiles.parse(user);
        YamlConfiguration b = YamlFiles.parse(bundled);
        YamlText.Merge m = YamlText.insertMissing(user, u, bundled, b);
        YamlConfiguration after = YamlFiles.parse(m.text);
        assertNull(YamlText.verify(YamlText.leaves(u), after, java.util.Collections.<String, Object>emptyMap()),
                m.text);
        for (String leaf : YamlText.leaves(b).keySet()) {
            if (!m.skipped.contains(leaf)) {
                assertTrue(after.contains(leaf), leaf + " missing after merge:\n" + m.text);
            }
        }
        return m.text;
    }

    @Test
    void wholeNestedSectionsAreCopiedWithTheirComments() throws Exception {
        String bundled = resource("config.yml");
        String user = bundled.replace("# Which events are sent to logs.admin-ids and logs-channel-id.\nlog-events:\n"
                + "  verified: true\n  wrong-code: true\n  attempts-exhausted: true\n  denied: true\n", "")
                .replaceAll("(?s)# SIT: a waiting player sits.*?hold-style: SIT\n", "")
                .replace("check-for-updates: true\n", "")
                .replace("server-name: 'My Minecraft Server'", "server-name: 'Mein Server' # mine");
        assertTrue(!user.contains("log-events:") && !user.contains("\nhold-style:")
                && !user.contains("check-for-updates"), "fixture");
        String merged = mergeAndCheck(user, bundled);
        assertTrue(merged.contains("# Which events are sent to logs.admin-ids and logs-channel-id.\nlog-events:\n"
                + "  verified: true\n"), merged);
        assertTrue(merged.startsWith(user), "only appended: every byte of the user's file is still in front");
        assertTrue(merged.contains("server-name: 'Mein Server' # mine"), "user's inline comment kept");
        assertEquals(comments(bundled), comments(merged), "every comment survives");
        assertEquals(YamlText.leaves(YamlFiles.parse(bundled)).keySet(), YamlText.leaves(YamlFiles.parse(merged)).keySet());
        // a second merge finds nothing to do
        YamlText.Merge again = YamlText.insertMissing(merged, YamlFiles.parse(merged), bundled, YamlFiles.parse(bundled));
        assertEquals(Java8.listOf(), again.inserted);
        assertEquals(merged, again.text);
    }

    @Test
    void messagesNestedTwoLevels() throws Exception {
        String bundled = resource("config.yml");
        String user = bundled.replace("    method-admin: 'administrator'\n", "")
                .replace("    value-none: '-'\n", "")
                .replace("    kick-message: ", "    kick-message-custom: ");
        String merged = mergeAndCheck(user, bundled);
        YamlConfiguration m = YamlFiles.parse(merged);
        assertEquals("administrator", m.getString(MessageKeys.DISCORD_METHOD_ADMIN));
        assertEquals("-", m.getString(MessageKeys.ADMIN_VALUE_NONE));
        assertTrue(merged.indexOf("value-none") < merged.indexOf("\n  usage:"), "inserted inside its section");
        assertTrue(merged.indexOf("    kick-message: ") < merged.indexOf("  auth-message:"),
                "a v3 text missing inside messages: goes to the end of its own section");
    }

    @Test
    void crlfFourSpacesAndNoTrailingNewline() throws Exception {
        String bundled = "a:\n  # comment b\n  b: 1\n  c:\n    d: 'x'\n    e: 'y'\nf: true\n";
        String user = "# mine\r\na:\r\n    b: 5\r\n    c:\r\n        d: 'kept'";
        String merged = mergeAndCheck(user, bundled);
        assertTrue(merged.contains("        e: 'y'\r\n"), merged);
        assertTrue(merged.contains("\r\nf: true\r\n"), merged);
        assertTrue(!merged.replace("\r\n", "").contains("\n"), "line separators stay CRLF");
        YamlConfiguration m = YamlFiles.parse(merged);
        assertEquals(5, m.getInt("a.b"));
        assertEquals("kept", m.getString("a.c.d"));
    }

    @Test
    void scalarWhereSectionExpectedIsLeftAlone() throws Exception {
        String bundled = "general:\n  x: 'a'\n  y: 'b'\nz: 1\n";
        String user = "general: 'oops'\n";
        YamlText.Merge m = YamlText.insertMissing(user, YamlFiles.parse(user), bundled, YamlFiles.parse(bundled));
        assertEquals(Java8.listOf("general.x", "general.y"), m.skipped);
        assertEquals(Java8.listOf("z"), m.inserted);
        assertEquals("oops", YamlFiles.parse(m.text).getString("general"));
    }

    @Test
    void flowMappingParentIsSkippedNotCorrupted() throws Exception {
        String bundled = "general:\n  x: 'a'\n  y: 'b'\n";
        String user = "general: {x: 'mine'}\n";
        YamlText.Merge m = YamlText.insertMissing(user, YamlFiles.parse(user), bundled, YamlFiles.parse(bundled));
        assertEquals(Java8.listOf("general.y"), m.skipped);
        assertEquals(user, m.text);
    }

    @Test
    void multiLineQuotedScalarWithKeyLikeContinuation() throws Exception {
        String bundled = "msg:\n  first: 'a'\n  second: 'b'\n  third: 'c'\nother: 1\n";
        String user = "msg:\n  first: 'line one\n  second: looks like a key\n  but is text'\n";
        String merged = mergeAndCheck(user, bundled);
        YamlConfiguration m = YamlFiles.parse(merged);
        assertEquals("line one second: looks like a key but is text", m.getString("msg.first"));
        assertEquals("b", m.getString("msg.second"));
        assertEquals("c", m.getString("msg.third"));
    }

    @Test
    void emptyKeyIsKeptAsItIs() throws Exception {
        // A4 fix pass M3: a key the owner left empty is never replaced or duplicated
        String bundled = "n:\n  events:\n    a: true\n    b: true\n  kick: 'default'\nother: 1\n";
        String user = "n:\n  # keep me\n  events:\n  kick:\n";
        YamlText.Merge m = YamlText.insertMissing(user, YamlFiles.parse(user), bundled, YamlFiles.parse(bundled));
        assertEquals(Java8.listOf("other"), m.inserted);
        assertTrue(m.text.startsWith(user), m.text);
        assertEquals(1, m.text.split("events:", -1).length - 1, m.text);
    }

    @Test
    void blockListsAndBlockScalarsAreSkippedCorrectly() throws Exception {
        String bundled = "r:\n  list:\n    - a\n  text: |\n    x: y\n  after: 1\nend: 2\n";
        String user = "r:\n  list:\n  - one\n  - two\n  text: |\n    k: v\n    more: lines\n";
        String merged = mergeAndCheck(user, bundled);
        YamlConfiguration m = YamlFiles.parse(merged);
        assertEquals(Java8.listOf("one", "two"), m.getStringList("r.list"));
        assertEquals("k: v\nmore: lines\n", m.getString("r.text"));
        assertEquals(1, m.getInt("r.after"));
    }

    @Test
    void emptyUserFileGetsEverything() throws Exception {
        String bundled = resource("fixtures/messages_tr.yml");
        String merged = mergeAndCheck("", bundled);
        assertEquals(YamlText.leaves(YamlFiles.parse(bundled)), YamlText.leaves(YamlFiles.parse(merged)));
    }

    @Test
    void setValueReplacesInPlaceAndRendersSafely() throws Exception {
        String text = resource("config.yml");
        String out = YamlText.setValue(text, ConfigKeys.BOT_TOKEN, YamlText.render("ab'c#d: e"));
        assertNotNull(out);
        out = YamlText.setValue(out, ConfigKeys.NOTIFICATIONS_ADMIN_IDS,
                YamlText.render(Java8.listOf("123456789012345678", "223456789012345678")));
        out = YamlText.setValue(out, ConfigKeys.VERIFICATION_ON_FAIL_COMMANDS, YamlText.render(Java8.listOf("a\nb")));
        out = YamlText.setValue(out, ConfigKeys.MYSQL_PORT, YamlText.render(3307));
        out = YamlText.setValue(out, ConfigKeys.RESTRICTIONS_ALLOWED_COMMANDS, YamlText.render(Java8.listOf("auth")));
        YamlConfiguration y = YamlFiles.parse(out);
        assertEquals("ab'c#d: e", y.getString(ConfigKeys.BOT_TOKEN));
        assertEquals(Java8.listOf("123456789012345678", "223456789012345678"), y.getStringList(ConfigKeys.NOTIFICATIONS_ADMIN_IDS));
        assertEquals(Java8.listOf("a\nb"), y.getStringList(ConfigKeys.VERIFICATION_ON_FAIL_COMMANDS));
        assertEquals(3307, y.getInt(ConfigKeys.MYSQL_PORT));
        assertEquals(Java8.listOf("auth"), y.getStringList(ConfigKeys.RESTRICTIONS_ALLOWED_COMMANDS));
        assertEquals(comments(text), comments(out));
        assertNull(YamlText.setValue(out, "no.such.key", "1"));
        assertNull(YamlText.setValue(out, "mysql", "1"), "sections are not leaves");
        Map<String, Object> before = YamlText.leaves(YamlFiles.parse(text));
        before.keySet().removeAll(Java8.listOf(ConfigKeys.BOT_TOKEN, ConfigKeys.NOTIFICATIONS_ADMIN_IDS,
                ConfigKeys.VERIFICATION_ON_FAIL_COMMANDS, ConfigKeys.MYSQL_PORT, ConfigKeys.RESTRICTIONS_ALLOWED_COMMANDS));
        assertNull(YamlText.verify(before, y, java.util.Collections.<String, Object>emptyMap()));
    }

    /** A4: untouched lines keep their bytes (mixed separators, no final newline); new lines get the common one. */
    @Test
    void docKeepsEveryOriginalByte() {
        String text = "a: 1\r\nb: 2\nc: 3\r\nd: 'no newline'";
        YamlText.Doc doc = YamlText.Doc.of(text);
        assertEquals(text, doc.text());
        doc.insert(doc.lines.size(), Java8.listOf("e: 4"));
        assertEquals(text + "\r\ne: 4\r\n", doc.text());
    }

    /** A4.1: a key whose old spelling is present is not added (the owner's value must not be shadowed). */
    @Test
    void aliasCountsAsPresent() throws Exception {
        String bundled = "code-length: 6\nother: 1\n";
        String user = "code-lenght: 8";
        YamlText.Merge m = YamlText.insertMissing(user, YamlFiles.parse(user), bundled, YamlFiles.parse(bundled),
                java.util.Collections.singletonMap("code-length", "code-lenght"));
        assertEquals(Java8.listOf("other"), m.inserted);
        assertEquals("code-lenght: 8\n\nother: 1\n", m.text);
    }
}

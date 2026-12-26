package io.github.eylexlive.discord2fa.command;

import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.core.Java8;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** {@link AuthCommand}: console safety, input joining, length cap, per-player rate limit, no tab completion. */
class AuthCommandTest {

    @Test
    void consoleIsRefusedWithoutACast() {
        CommandHarness h = new CommandHarness();
        ConsoleCommandSender c = h.console();
        h.authCommand.onCommand(c, null, "auth", new String[] {"123456"});
        assertEquals(h.text(MessageKeys.GENERAL_PLAYER_ONLY), h.drain(c));
        verify(h.auth, never()).submitCode(any(), anyString());
    }

    @Test
    void argumentsAreJoinedWithoutSpaces() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        h.authCommand.onCommand(p, null, "auth", new String[] {"ABCD-", "EFGH", " 23 "});
        verify(h.auth).submitCode(p, "ABCD-EFGH23");
        assertEquals(Java8.listOf(), h.drain(p), "the flow sends every result text itself");
    }

    @Test
    void emptyOrOverlongInputShowsUsage() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        h.authCommand.onCommand(p, null, "auth", new String[0]);
        h.authCommand.onCommand(p, null, "auth", new String[] {"  "});
        StringBuilder huge = new StringBuilder();
        for (int i = 0; i <= AuthCommand.MAX_INPUT; i++) {
            huge.append('9');
        }
        h.authCommand.onCommand(p, null, "auth", new String[] {huge.toString()});
        List<String> usage = h.text(MessageKeys.CHALLENGE_AUTH_USAGE);
        assertEquals(Java8.listOf(usage.get(0), usage.get(0), usage.get(0)), h.drain(p));
        verify(h.auth, never()).submitCode(any(), anyString());
    }

    @Test
    void secondCodeWithinASecondIsDropped() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        Player q = h.player("Alex", false);
        AtomicLong now = new AtomicLong(1_000_000_000L);
        AuthCommand cmd = new AuthCommand(h.auth, h.messages::get, now::get);
        cmd.onCommand(p, null, "auth", new String[] {"111111"});
        cmd.onCommand(p, null, "auth", new String[] {"222222"});
        cmd.onCommand(q, null, "auth", new String[] {"333333"});
        verify(h.auth).submitCode(p, "111111");
        verify(h.auth, never()).submitCode(p, "222222");
        verify(h.auth).submitCode(q, "333333");
        assertEquals(h.text(MessageKeys.CHALLENGE_TOO_FAST), h.drain(p), "the dropped code is answered");
        now.addAndGet(1_000_000_000L);
        cmd.onCommand(p, null, "auth", new String[] {"444444"});
        verify(h.auth, times(1)).submitCode(p, "444444");
    }

    @Test
    void tabCompletionIsEmptyNeverNull() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        List<String> out = h.authCommand.onTabComplete(p, null, "auth", new String[] {""});
        assertNotNull(out);
        assertEquals(0, out.size());
    }
}

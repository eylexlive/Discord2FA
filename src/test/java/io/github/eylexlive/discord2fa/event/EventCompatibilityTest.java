package io.github.eylexlive.discord2fa.event;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

/** v3 API compatibility: same package, names, (Player) constructors, getPlayer, getHandlerList. */
class EventCompatibilityTest {

    private final Player player = Mockito.mock(Player.class);

    @Test
    void completeEvent() throws Exception {
        AuthCompleteEvent v3 = new AuthCompleteEvent(player);
        assertSame(player, v3.getPlayer());
        assertEquals(AuthCompleteEvent.Method.CODE, v3.getMethod());
        assertSame(AuthCompleteEvent.getHandlerList(), v3.getHandlers());
        assertEquals(AuthCompleteEvent.Method.BUTTON, new AuthCompleteEvent(player, AuthCompleteEvent.Method.BUTTON).getMethod());
        assertFalse(v3.isAsynchronous());
        AuthCompleteEvent.class.getConstructor(Player.class);
        AuthCompleteEvent.class.getMethod("getHandlerList");
    }

    @Test
    void failEvent() throws Exception {
        AuthFailEvent v3 = new AuthFailEvent(player);
        assertSame(player, v3.getPlayer());
        assertEquals(AuthFailEvent.Reason.ATTEMPTS_EXHAUSTED, v3.getReason());
        assertSame(AuthFailEvent.getHandlerList(), v3.getHandlers());
        assertEquals(AuthFailEvent.Reason.DENIED, new AuthFailEvent(player, AuthFailEvent.Reason.DENIED).getReason());
        assertFalse(v3.isAsynchronous());
        AuthFailEvent.class.getConstructor(Player.class);
    }
}

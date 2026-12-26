package io.github.eylexlive.discord2fa.command;

import io.github.eylexlive.discord2fa.auth.AuthService;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * {@code /auth <code>} (alias {@code dcauth}). Package D owns the bodies.
 *
 * <p>Contract: console → {@code v4-messages.general.player-only} (no cast without {@code instanceof}, v3 defect 10); no
 * argument → {@code messages.auth-command.help-message}; otherwise {@link AuthService#submitCode(org.bukkit.entity.Player, String)}
 * with the arguments joined without spaces (backup codes may be typed with spaces or dashes). Tab completion
 * returns an empty list (never suggest codes or player names).
 *
 * <p>Package D additions: input longer than {@value #MAX_INPUT} characters is answered with the usage text and never
 * reaches the flow (no code or backup code is that long); a player may submit at most one code per
 * {@value #MIN_INTERVAL_MILLIS} ms (a second submission inside that window is dropped without consuming an attempt;
 * and answered with {@code v4-messages.login.too-fast}). Whether the player
 * has anything to verify, the constant-time comparison and the attempt counting are {@link AuthService}'s
 * ({@code messages.auth-command.already-verified-message} etc.). The typed input is never logged.
 */
public final class AuthCommand implements TabExecutor {

    /** Longest input passed on (a backup code with separators is far shorter). */
    static final int MAX_INPUT = 64;
    /** Minimum time between two submissions of one player. */
    static final long MIN_INTERVAL_MILLIS = 1000L;

    private final AuthService auth;
    private final Supplier<Messages> messages;
    private final LongSupplier nanoClock;
    private final Map<UUID, Long> lastSubmit = new ConcurrentHashMap<>();

    /**
     * @param auth     the flow
     * @param messages messages supplier
     */
    public AuthCommand(AuthService auth, Supplier<Messages> messages) {
        this(auth, messages, System::nanoTime);
    }

    /** Test constructor with a monotonic nanosecond clock. */
    AuthCommand(AuthService auth, Supplier<Messages> messages, LongSupplier nanoClock) {
        this.auth = Objects.requireNonNull(auth, "auth");
        this.messages = Objects.requireNonNull(messages, "messages");
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Messages m = messages.get();
        if (!(sender instanceof Player)) {
            m.send(sender, MessageKeys.GENERAL_PLAYER_ONLY);
            return true;
        }
        Player player = (Player) sender;
        StringBuilder sb = new StringBuilder();
        if (args != null) {
            for (String a : args) {
                if (a != null) {
                    sb.append(a.trim());
                }
            }
        }
        String input = sb.toString();
        if (input.isEmpty() || input.length() > MAX_INPUT) {
            m.send(sender, MessageKeys.CHALLENGE_AUTH_USAGE);
            return true;
        }
        if (!allow(player.getUniqueId())) {
            m.send(sender, MessageKeys.CHALLENGE_TOO_FAST);
            return true;
        }
        auth.submitCode(player, input);
        return true;
    }

    /** @return true if the player may submit now (and records the submission) */
    boolean allow(UUID player) {
        long now = nanoClock.getAsLong();
        long window = TimeUnit.MILLISECONDS.toNanos(MIN_INTERVAL_MILLIS);
        Long last = lastSubmit.get(player);
        if (last != null && now - last < window) {
            return false;
        }
        lastSubmit.put(player, now);
        if (lastSubmit.size() > 512) {
            // bounded: forget entries whose window is over (players who left are never looked up again)
            for (Iterator<Map.Entry<UUID, Long>> it = lastSubmit.entrySet().iterator(); it.hasNext(); ) {
                if (now - it.next().getValue() >= window) {
                    it.remove();
                }
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        return new ArrayList<>(); // never null: Bukkit would fall back to online player names
    }
}

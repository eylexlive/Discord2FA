package io.github.eylexlive.discord2fa.compat;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/**
 * A6.1: one blank line between two blocks of chat that Discord2FA sends to the same player, never two, none inside a
 * block. The one place that knows what was last sent to a player; every chat line of the plugin passes through
 * {@link #sendLine} or {@link #beforeLine} ({@code Messages#send}, {@code Clickable#send}, the plain fallbacks).
 *
 * <h2>What a block is</h2>
 * One logical message: everything sent to one player for one event (the hold instruction, one reminder, a delivery
 * report, the answer to {@code /auth}, the success text, a notice such as "no backup codes", the help page, a status
 * report, a list of codes, an admin answer). Rules:
 * <ul>
 *   <li>{@link #begin(CommandSender, Object)} at the entry point of an event declares the start of a block of that
 *       kind. A second {@code begin} with an equal kind in the same server tick continues that block; a different
 *       kind starts a new one. {@link #begin(CommandSender)} always starts a new block (async replies).</li>
 *   <li>Lines sent without a {@code begin} join the block that is open in the same tick; in a later tick they open
 *       a new anonymous block (the fallback for every path nobody marked, e.g. a thread hop back to the server).</li>
 *   <li>Two reminders of the same kind are separate blocks: they are never in the same tick.</li>
 *   <li>A new block starts with one blank line, so it is also set off from unrelated server chat before it,
 *       unless its first line is blank already (the v3 hold texts open with {@code ' %nl%'}) or the line sent right
 *       before it in the same tick was blank. Whitespace-only lines (colour codes ignored) count as blank. The blank
 *       line is a single space: an empty string is dropped by some server versions.</li>
 *   <li>The blank line is inserted lazily, right before the first real line of the block: a disabled message (empty
 *       text) adds nothing.</li>
 *   <li>Only players are tracked; the console and other senders get the lines unchanged.</li>
 *   <li>Off ({@code chat-spacing: false}) or not installed (unit tests of other classes): lines pass unchanged.</li>
 * </ul>
 *
 * <p>Ticks come from {@link #tick()}, which the plugin calls from a one-tick repeating task; a tick is only used to
 * tell "the same moment" from "later". Threading: everything runs on the server thread; the map is concurrent and
 * each player's state is guarded by its own lock, so a stray call from another thread cannot corrupt it.
 */
public final class ChatSpacing {

    /** The line sent as a blank line. */
    public static final String BLANK = " ";

    private static volatile BooleanSupplier enabled;
    private static volatile long tick;
    private static final Map<UUID, State> STATES = new ConcurrentHashMap<>();
    /** Kind of the anonymous blocks opened by a line without {@code begin} in a new tick. */
    private static final Object ANONYMOUS = new Object() {
        @Override
        public String toString() {
            return "anonymous";
        }
    };

    private ChatSpacing() {
    }

    /** Per-player state of the last block. */
    static final class State {
        /** Tick of the last line (or of the pending begin). */
        long tick = Long.MIN_VALUE;
        /** Kind of the open block. */
        Object kind;
        /** A begin asked for a new block that has not sent a line yet. */
        boolean pending;
        Object pendingKind;
        long pendingTick = Long.MIN_VALUE;
        /** The last line sent was blank. */
        boolean lastBlank;
    }

    // ------------------------------------------------------------------ set-up

    /**
     * Turns spacing on for the plugin. {@code isEnabled} is read at every line, so a reload of {@code chat-spacing}
     * takes effect at once.
     *
     * @param isEnabled {@code chat-spacing}; null = off
     */
    public static void install(BooleanSupplier isEnabled) {
        enabled = isEnabled;
    }

    /** Turns spacing off and forgets every player (plugin disable, tests). */
    public static void reset() {
        enabled = null;
        STATES.clear();
    }

    /** Called once per server tick by the plugin's repeating task (and by tests). */
    public static void tick() {
        tick++;
    }

    /** @return the current tick counter (tests) */
    static long currentTick() {
        return tick;
    }

    /**
     * Forgets a player (quit).
     *
     * @param playerId the player's UUID; null is ignored
     */
    public static void forget(UUID playerId) {
        if (playerId != null) {
            STATES.remove(playerId);
        }
    }

    /** @return whether spacing applies to this recipient now */
    static boolean active(CommandSender to) {
        BooleanSupplier e = enabled;
        if (e == null || !(to instanceof Player)) {
            return false;
        }
        try {
            return e.getAsBoolean() && ((Player) to).getUniqueId() != null;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    // ------------------------------------------------------------------ blocks

    /**
     * Declares the start of a block of {@code kind} for {@code to} (see the class doc). Server thread.
     *
     * @param to   the recipient (non-players are ignored)
     * @param kind what the block is (equal kinds in the same tick are one block); null = a new block every time
     */
    public static void begin(CommandSender to, Object kind) {
        if (!active(to)) {
            return;
        }
        State s = STATES.computeIfAbsent(((Player) to).getUniqueId(), k -> new State());
        synchronized (s) {
            long now = tick;
            if (kind != null) {
                if (s.pending && s.pendingTick == now && kind.equals(s.pendingKind)) {
                    return;
                }
                if (!s.pending && s.tick == now && kind.equals(s.kind)) {
                    return; // same event, same moment: one block
                }
            }
            s.pending = true;
            s.pendingKind = kind == null ? new Object() : kind;
            s.pendingTick = now;
        }
    }

    /**
     * Always starts a new block (an asynchronous reply, a thread hop back to the server).
     *
     * @param to the recipient
     */
    public static void begin(CommandSender to) {
        begin(to, null);
    }

    /**
     * Sends one line through the tracker: the blank line first when the line opens a new block.
     *
     * @param to   recipient; null is ignored
     * @param line legacy text (null = empty)
     */
    public static void sendLine(CommandSender to, String line) {
        if (to == null) {
            return;
        }
        String text = line == null ? "" : line;
        if (CommandMentions.wanted(text) && Clickable.canClick(to)) {
            // A6 follow-up: a mention of the plugin's commands becomes a suggest click (Clickable counts the line)
            Clickable.sendStyled(to, text, Clickable.Part.text(text));
            return;
        }
        sendLineAsIs(to, text);
    }

    /** {@link #sendLine} without the command linkifier (the plain fallbacks of {@link Clickable}). */
    static void sendLineAsIs(CommandSender to, String line) {
        if (to == null) {
            return;
        }
        String text = line == null ? "" : line;
        beforeLine(to, text);
        to.sendMessage(text);
    }

    /**
     * Must be called right before a line goes to {@code to} by any other means (components); sends the blank line
     * when the line opens a new block and records the line.
     *
     * @param to   recipient
     * @param line the line's visible text with colour codes (for the blank test)
     */
    public static void beforeLine(CommandSender to, String line) {
        if (!active(to)) {
            return;
        }
        boolean blank = isBlank(line);
        State s = STATES.computeIfAbsent(((Player) to).getUniqueId(), k -> new State());
        boolean sendBlank;
        synchronized (s) {
            long now = tick;
            boolean pendingNow = s.pending && s.pendingTick == now;
            boolean newBlock = pendingNow || s.tick != now;
            boolean previousBlank = s.tick == now && s.lastBlank;
            sendBlank = newBlock && !blank && !previousBlank;
            if (newBlock) {
                s.kind = pendingNow ? s.pendingKind : ANONYMOUS;
            }
            s.pending = false;
            s.pendingKind = null;
            s.tick = now;
            s.lastBlank = blank;
        }
        if (sendBlank) {
            to.sendMessage(BLANK);
        }
    }

    /**
     * @param line legacy text (null = blank)
     * @return true if the line shows nothing (whitespace and colour codes only)
     */
    public static boolean isBlank(String line) {
        if (line == null) {
            return true;
        }
        String stripped = ChatColor.stripColor(line);
        return stripped == null || stripped.trim().isEmpty();
    }

    // ------------------------------------------------------------------ alignment (A6 follow-up, 22 Nov evening)

    /**
     * The indent of a multi-line text: the visible leading spaces (colour codes ignored) that all its non-blank lines
     * share. The v3 hold texts ({@code messages.auth-message.format-1}) render every line with one leading space
     * (YAML folding of the {@code %nl%} lines); a v4 line sent in the same block is aligned to it with
     * {@link #align(List, String)}.
     *
     * @param lines rendered lines (null = none)
     * @return the shared leading spaces, "" when there are none (or no non-blank line)
     */
    public static String indentOf(List<String> lines) {
        int min = -1;
        if (lines != null) {
            for (String line : lines) {
                if (isBlank(line)) {
                    continue;
                }
                int n = leadingSpaces(line);
                min = min < 0 ? n : Math.min(min, n);
            }
        }
        return min <= 0 ? "" : spaces(min);
    }

    /**
     * Aligns the lines of a text to {@code indent}: a non-blank line with fewer visible leading spaces gets the
     * missing ones in front (before its colour codes); blank lines and lines indented already stay as they are.
     *
     * @param lines  rendered lines
     * @param indent from {@link #indentOf}
     * @return the aligned lines (a new list)
     */
    public static List<String> align(List<String> lines, String indent) {
        List<String> out = new java.util.ArrayList<>(lines.size());
        for (String line : lines) {
            out.add(align(line, indent));
        }
        return out;
    }

    /** @return {@code line} aligned to {@code indent} (see {@link #align(List, String)}) */
    public static String align(String line, String indent) {
        if (indent == null || indent.isEmpty() || isBlank(line)) {
            return line;
        }
        int missing = indent.length() - leadingSpaces(line);
        return missing <= 0 ? line : spaces(missing) + line;
    }

    private static int leadingSpaces(String line) {
        String visible = ChatColor.stripColor(line);
        int n = 0;
        while (visible != null && n < visible.length() && visible.charAt(n) == ' ') {
            n++;
        }
        return n;
    }

    private static String spaces(int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append(' ');
        }
        return sb.toString();
    }

    /** Tests: the state of a player, or null. */
    static State stateOf(UUID playerId) {
        return STATES.get(Objects.requireNonNull(playerId));
    }
}

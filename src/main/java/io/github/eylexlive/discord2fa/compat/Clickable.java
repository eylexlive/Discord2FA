package io.github.eylexlive.discord2fa.compat;

import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.logging.Level;

/**
 * A5.1.7 / A5.2.2 / A5.2.3: one chat line made of {@link Part}s, each optionally clickable and with a hover text,
 * sent through the BungeeCord chat API ({@code player.spigot().sendMessage(BaseComponent...)}) where it exists and
 * as plain legacy text everywhere else. The server translates the components into each client's wire format
 * (JSON before 1.20.3, NBT after, the 1.21.5 {@code click_event} shape on 1.21.5+), so nothing here depends on the
 * version ({@code docs/v4-notes/COMPAT-CLICK-AND-FLOW.md} section 3).
 *
 * <pre>
 * Clickable.send(player,
 *         Clickable.Part.text("&amp;7Your code: "),
 *         Clickable.Part.text("&amp;f&amp;l" + code).copy(code).hover("&amp;7Write this down"));
 * </pre>
 *
 * <p>Rules:
 * <ul>
 *   <li>Console and every non-player sender get the plain line ({@code sendMessage(String)}), so do servers without
 *       the chat API (feature-detected once; a {@link LinkageError} or {@link UnsupportedOperationException} at send
 *       time switches the plugin to plain text for good).</li>
 *   <li>{@code &} and {@code §} colour codes are translated in both paths, and the colour/format state carries from
 *       one part to the next exactly as in the concatenated legacy line, so both paths render the same.</li>
 *   <li>{@link Part#copy(String)} becomes {@code copy_to_clipboard} only where {@link #canCopy(Player)} is true;
 *       otherwise the part is plain text (its hover is kept) with NO click event at all. It never degrades to
 *       {@code suggest_command}: a suggested backup code is one Enter away from public chat.</li>
 *   <li>{@link Part#url(String)} is attached only for {@code http}/{@code https} URLs with a host; anything else is
 *       plain text.</li>
 *   <li>A part has at most one click; the last of {@code run}/{@code suggest}/{@code copy}/{@code url} wins.</li>
 *   <li>Every part must read correctly as plain text (show the command, code or URL itself): Bedrock players
 *       (Geyser), old clients and the console never see the click.</li>
 * </ul>
 *
 * <p>Threading: call from the server's main thread (it reads the plugin manager and the player). The one-time
 * probes are cached in volatile fields; a concurrent first call at worst probes twice.
 *
 * <p>Version facts: the chat API with {@code ClickEvent(Action, String)}, {@code HoverEvent(Action,
 * BaseComponent[])} and {@code TextComponent.fromLegacyText} exists on every matrix version (1.8.8 to 26.3, the
 * build's API matrix verifies the direct references); {@code COPY_TO_CLIPBOARD} exists from 1.15/1.16 and is looked
 * up by name. Values of run/suggest longer than 100 characters are cut by 1.8-1.10 clients.
 */
public final class Clickable {

    /** Protocol number of Minecraft 1.16 (ViaVersion's {@code getPlayerVersion}). */
    static final int PROTOCOL_1_16 = 735;

    /** null = not probed yet; TRUE/FALSE = the chat API is usable. */
    private static volatile Boolean components;
    private static volatile Env env = new BukkitEnv();
    /** A6.2: players without clickable chat (Bedrock); null = nobody. */
    private static volatile java.util.function.Predicate<UUID> noClick;

    private Clickable() {
    }

    /** The click a part asks for. */
    enum Click {
        RUN, SUGGEST, COPY, URL
    }

    /** One piece of the line: legacy text plus an optional click and hover. Not thread-safe; build, then send. */
    public static final class Part {
        final String text;
        Click click;
        String value;
        String hover;

        private Part(String legacy) {
            this.text = legacy == null ? "" : legacy;
        }

        /**
         * @param legacy text with {@code &} or {@code §} colour codes (null = empty)
         * @return a new plain part
         */
        public static Part text(String legacy) {
            return new Part(legacy);
        }

        /**
         * Runs {@code command} when clicked (sent by the client at once on 1.8; 1.21.6+ may ask first). Use only for
         * argument-less, harmless commands.
         *
         * @param command e.g. {@code /discord2fa status}
         * @return this part
         */
        public Part run(String command) {
            return click(Click.RUN, command);
        }

        /**
         * Puts {@code command} into the chat box when clicked.
         *
         * @param command e.g. {@code /discord2fa info }
         * @return this part
         */
        public Part suggest(String command) {
            return click(Click.SUGGEST, command);
        }

        /**
         * Copies {@code value} to the clipboard when clicked, only for players for whom {@link #canCopy(Player)} is
         * true; for everyone else the part stays plain text (never a suggestion).
         *
         * @param value the text to copy (the part's text should show it too)
         * @return this part
         */
        public Part copy(String value) {
            return click(Click.COPY, value);
        }

        /**
         * Opens {@code url} when clicked, only for {@code http}/{@code https} URLs; otherwise plain text.
         *
         * @param url the URL (the part's text should show it too)
         * @return this part
         */
        public Part url(String url) {
            return click(Click.URL, url);
        }

        /**
         * @param legacy hover text with {@code &}/{@code §} colour codes; null or empty removes it
         * @return this part
         */
        public Part hover(String legacy) {
            this.hover = legacy == null || legacy.isEmpty() ? null : legacy;
            return this;
        }

        private Part click(Click kind, String v) {
            if (v == null || v.isEmpty()) {
                this.click = null;
                this.value = null;
            } else {
                this.click = kind;
                this.value = v;
            }
            return this;
        }

        @Override
        public String toString() {
            return "Part[" + text + (click == null ? "" : ", " + click) + (hover == null ? "" : ", hover") + "]";
        }

        /** @return the click kind ({@code run}, {@code suggest}, {@code copy}, {@code url}) or null; for tests */
        public String clickKind() {
            return click == null ? null : click.name().toLowerCase(Locale.ROOT);
        }

        /** @return the click value (command, copied text, URL) or null; for tests */
        public String clickValue() {
            return value;
        }

        /** @return the legacy text of this part */
        public String text() {
            return text;
        }
    }

    // ------------------------------------------------------------------ API

    /**
     * Sends one chat line. Main thread.
     *
     * @param to    recipient; null is ignored
     * @param parts the pieces of the line (null parts are skipped)
     */
    public static void send(CommandSender to, Part... parts) {
        Part[] list = parts == null ? new Part[0] : parts;
        sendStyled(to, null, list);
    }

    /**
     * A6.2: sends one line whose clickable rendering ({@code parts}, styled as buttons or commands) differs from its
     * plain rendering ({@code plain}, which says what to type). Recipients for whom {@link #canClick} is false get
     * {@code plain}; so does everyone when the components fail at send time, so a server that cannot click never
     * shows a styled "button" that does nothing. Goes through {@link ChatSpacing}. Main thread.
     *
     * @param to    recipient; null is ignored
     * @param plain the plain line ({@code &} or {@code §} codes); null = the parts' text concatenated
     * @param parts the clickable pieces of the line (null parts are skipped)
     */
    public static void sendStyled(CommandSender to, String plain, Part... parts) {
        if (to == null) {
            return;
        }
        Part[] list = parts == null ? new Part[0] : parts;
        String line = plain == null ? legacyLine(list) : colors(plain);
        if (!canClick(to)) {
            sendPlain(to, line);
            return;
        }
        Player player = (Player) to;
        list = CommandMentions.expand(list); // A6 follow-up: mentions of the plugin's commands suggest them
        boolean copy = wantsCopy(list) && canCopy(player);
        BaseComponent[] built;
        try {
            built = Components.build(list, copy);
        } catch (LinkageError e) {
            components = Boolean.FALSE; // this server cannot build components: plain text from now on
            log(Level.FINE, "Clickable: chat components unavailable, sending plain text", e);
            sendPlain(to, line);
            return;
        } catch (RuntimeException e) {
            log(Level.FINE, "Clickable: this line could not be built, sent as plain text", e); // only this line
            sendPlain(to, line);
            return;
        }
        ChatSpacing.beforeLine(to, legacyLine(list));
        try {
            player.spigot().sendMessage(built);
        } catch (LinkageError | UnsupportedOperationException e) {
            components = Boolean.FALSE; // this server cannot send components: plain text from now on
            log(Level.FINE, "Clickable: chat components unavailable, sending plain text", e);
            sendPlainNoSpacing(to, line);
        } catch (RuntimeException e) {
            log(Level.FINE, "Clickable: component line failed, sent as plain text", e);
            sendPlainNoSpacing(to, line);
        }
    }

    /** The plain form through {@link ChatSpacing} (one or more lines). */
    private static void sendPlain(CommandSender to, String text) {
        for (String l : text.split("\n", -1)) {
            ChatSpacing.sendLineAsIs(to, l); // never linkified again (no loop when components fail)
        }
    }

    /** The plain form after the tracker already counted the line (the first line replaces the failed one). */
    private static void sendPlainNoSpacing(CommandSender to, String text) {
        String[] lines = text.split("\n", -1);
        to.sendMessage(lines[0]);
        for (int i = 1; i < lines.length; i++) {
            ChatSpacing.sendLineAsIs(to, lines[i]);
        }
    }

    /**
     * A6.2: whether run / suggest clicks reach this recipient: a player, a server with the chat component API, and
     * not a player the plugin treats as Bedrock (Geyser shows no clickable chat; {@link #setNoClickCheck}). Copy
     * needs {@link #canCopy} on top. Main thread.
     *
     * @param to the recipient
     * @return true if a styled button would really be clickable for {@code to}
     */
    public static boolean canClick(CommandSender to) {
        if (!(to instanceof Player) || !componentsAvailable()) {
            return false;
        }
        java.util.function.Predicate<UUID> check = noClick;
        if (check == null) {
            return true;
        }
        try {
            return !check.test(((Player) to).getUniqueId());
        } catch (RuntimeException e) {
            return true; // unknown = Java player (the Bedrock check's own rule)
        }
    }

    /**
     * A6.2: players for whom clicks are unavailable although the server has them (Bedrock players through Geyser;
     * Integration passes the Floodgate check). Null = nobody.
     *
     * @param check predicate on the player UUID; must not throw
     */
    public static void setNoClickCheck(java.util.function.Predicate<UUID> check) {
        noClick = check;
    }

    /**
     * Whether a click-to-copy may be sent to this player: the server's {@code ClickEvent.Action} has
     * {@code COPY_TO_CLIPBOARD} AND the client is known to be 1.16 or newer. With ViaVersion the client protocol
     * is asked ({@code Via.getAPI().getPlayerVersion(uuid)}, unknown = no); without it the client has the server's
     * version, which must itself be 1.16+, unless a proxy (spigot.yml {@code bungeecord}, Paper velocity forwarding,
     * as {@link ProxyDetector} reads them) or ProtocolSupport may translate for older clients, in which case no.
     * Main thread.
     *
     * @param p the player
     * @return true only when copy is known to arrive as copy
     */
    public static boolean canCopy(Player p) {
        if (p == null || !canClick(p)) {
            return false;
        }
        Env e = env;
        try {
            if (!e.serverHasCopy()) {
                return false;
            }
            return copyAllowed(true, e.viaProtocol(p.getUniqueId()), e.otherTranslator(), e.proxy(), e.server116());
        } catch (RuntimeException | LinkageError ex) {
            log(Level.FINE, "Clickable: copy check failed; no copy", ex);
            return false;
        }
    }

    /**
     * Follow-up 22 Nov: splits one rendered line at marker strings (placeholder values a caller rendered in place of
     * a code) so that only the code itself is click-to-copy. Every occurrence of a marker becomes a part that shows
     * and {@link Part#copy copies} the marker's value, with {@code hover}; the text around it stays plain. Colours
     * carry across the parts as in the plain line (see {@link #send}), so {@code &f&l%code%} stays white and bold.
     *
     * @param line    a rendered line (colour codes already translated or not)
     * @param markers marker → value (shown and copied); markers must not overlap; empty values are ignored
     * @param hover   hover text of the copy parts, may be null
     * @return the parts, in order (one plain part when no marker occurs)
     */
    public static Part[] copyMarked(String line, java.util.Map<String, String> markers, String hover) {
        String rest = line == null ? "" : line;
        List<Part> out = new ArrayList<>();
        while (!rest.isEmpty()) {
            int at = -1;
            String found = null;
            for (java.util.Map.Entry<String, String> e : markers.entrySet()) {
                int i = e.getKey().isEmpty() ? -1 : rest.indexOf(e.getKey());
                if (i >= 0 && (at < 0 || i < at)) {
                    at = i;
                    found = e.getKey();
                }
            }
            if (found == null) {
                out.add(Part.text(rest));
                break;
            }
            if (at > 0) {
                out.add(Part.text(rest.substring(0, at)));
            }
            String value = markers.get(found);
            if (value != null && !value.isEmpty()) {
                out.add(Part.text(value).copy(value).hover(hover));
            }
            rest = rest.substring(at + found.length());
        }
        return out.toArray(new Part[0]);
    }

    /**
     * Follow-up 22 Nov: the plain form of a line made for {@link #copyMarked}: every marker replaced by its value.
     *
     * @param line    the rendered line
     * @param markers marker → value
     * @return the line as plain text
     */
    public static String replaceMarked(String line, java.util.Map<String, String> markers) {
        String out = line == null ? "" : line;
        for (java.util.Map.Entry<String, String> e : markers.entrySet()) {
            if (!e.getKey().isEmpty()) {
                out = out.replace(e.getKey(), e.getValue() == null ? "" : e.getValue());
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ pure rules (tested)

    /**
     * The click-to-copy rule (A5.2.2).
     *
     * @param serverHasCopy   the server's chat API has {@code COPY_TO_CLIPBOARD}
     * @param viaProtocol     ViaVersion's protocol for the client; null when ViaVersion is not installed, -1 unknown
     * @param otherTranslator another protocol translator (ProtocolSupport) is installed
     * @param proxy           a BungeeCord/Velocity proxy was detected
     * @param server116       the server itself is 1.16+ (its chat API has {@code ChatColor.of})
     * @return whether copy may be sent
     */
    static boolean copyAllowed(boolean serverHasCopy, Integer viaProtocol, boolean otherTranslator, boolean proxy,
                               boolean server116) {
        if (!serverHasCopy) {
            return false;
        }
        if (viaProtocol != null) {
            return viaProtocol >= PROTOCOL_1_16;
        }
        return !otherTranslator && !proxy && server116;
    }

    /**
     * What a part's click becomes for one recipient. Never {@link Click#SUGGEST} unless the part asked for a
     * suggestion: a copy that cannot be sent is no click at all.
     *
     * @param part        the part
     * @param copyAllowed {@link #canCopy(Player)} for the recipient
     * @return the click to attach, or null for plain text
     */
    static Click effectiveClick(Part part, boolean copyAllowed) {
        if (part.click == null) {
            return null;
        }
        switch (part.click) {
            case RUN:
            case SUGGEST:
                return part.click;
            case COPY:
                return copyAllowed ? Click.COPY : null;
            case URL:
                return isHttpUrl(part.value) ? Click.URL : null;
            default:
                return null;
        }
    }

    /**
     * @param url candidate
     * @return true for an absolute {@code http}/{@code https} URL with a host
     */
    static boolean isHttpUrl(String url) {
        if (url == null || url.trim().length() != url.length() || url.isEmpty()) {
            return false;
        }
        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme();
            if (scheme == null) {
                return false;
            }
            String s = scheme.toLowerCase(Locale.ROOT);
            return (s.equals("http") || s.equals("https")) && uri.getHost() != null && !uri.getHost().isEmpty();
        } catch (java.net.URISyntaxException e) {
            return false;
        }
    }

    /**
     * @param text text with {@code &} codes (null = empty)
     * @return the text with {@code &} codes turned into {@code §} codes
     */
    static String colors(String text) {
        return text == null || text.isEmpty() ? "" : ChatColor.translateAlternateColorCodes('&', text);
    }

    /**
     * @param parts the parts
     * @return the plain line: every part's text, colours translated, concatenated
     */
    static String legacyLine(Part... parts) {
        StringBuilder sb = new StringBuilder();
        if (parts != null) {
            for (Part p : parts) {
                if (p != null) {
                    sb.append(colors(p.text));
                }
            }
        }
        return sb.toString();
    }

    private static boolean wantsCopy(Part[] parts) {
        for (Part p : parts) {
            if (p != null && p.click == Click.COPY) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ detection

    static boolean componentsAvailable() {
        Boolean c = components;
        if (c == null) {
            boolean ok;
            try {
                ok = Components.probe();
            } catch (LinkageError | RuntimeException e) {
                log(Level.FINE, "Clickable: no BungeeCord chat API; lines are plain text", e);
                ok = false;
            }
            components = c = ok;
        }
        return c;
    }

    /** Tests: replaces the environment and forgets the probes. */
    static void setEnvForTests(Env e, Boolean componentsState) {
        env = e == null ? new BukkitEnv() : e;
        components = componentsState;
    }

    private static void log(Level level, String message, Throwable t) {
        try {
            java.util.logging.Logger l = Bukkit.getLogger();
            if (l != null) {
                l.log(level, message, t);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // no server (unit tests) or no logger: nothing to report to
        }
    }

    /** What {@link #canCopy} needs to know about the server; replaced in tests. */
    interface Env {
        boolean serverHasCopy();

        /** @return ViaVersion's protocol for the player, -1 unknown, null when ViaVersion is not installed */
        Integer viaProtocol(UUID player);

        boolean otherTranslator();

        boolean proxy();

        boolean server116();
    }

    /** The real server. Each answer except the per-player protocol is computed once. */
    static final class BukkitEnv implements Env {
        private volatile Boolean copy;
        private volatile Boolean proxy;
        private volatile Boolean server116;
        private volatile ClassLoader viaLoader;
        private volatile ApiElement[] viaElements;

        @Override
        public boolean serverHasCopy() {
            Boolean c = copy;
            if (c == null) {
                copy = c = Components.serverHasCopy();
            }
            return c;
        }

        @Override
        public Integer viaProtocol(UUID player) {
            Plugin via = Bukkit.getPluginManager().getPlugin("ViaVersion");
            if (via == null || !via.isEnabled()) {
                return null;
            }
            try {
                ApiElement[] api = viaApi(via.getClass().getClassLoader());
                if (api == null) {
                    return -1;
                }
                Object instance = api[0].method().invoke(null);
                Object v = instance == null ? null : api[1].method().invoke(instance, player);
                return v instanceof Integer ? (Integer) v : -1;
            } catch (IllegalAccessException | InvocationTargetException | RuntimeException | LinkageError e) {
                log(Level.FINE, "Clickable: ViaVersion did not answer the client version", e);
                return -1;
            }
        }

        /** @return {getAPI, getPlayerVersion} of ViaVersion 4+ or of the 2.x/3.x package, or null */
        private ApiElement[] viaApi(ClassLoader loader) {
            ApiElement[] cached = viaElements;
            if (cached != null && viaLoader == loader) {
                return cached;
            }
            ApiElement[] found = null;
            String[][] candidates = {
                    {"com/viaversion/viaversion/api/Via", "com/viaversion/viaversion/api/ViaAPI"},
                    {"us/myles/ViaVersion/api/Via", "us/myles/ViaVersion/api/ViaAPI"}};
            for (String[] c : candidates) {
                ApiElement getApi = new ApiElement(ApiElement.Kind.STATIC_METHOD, c[0], "getAPI",
                        "()L" + c[1] + ";", "no ViaVersion API: no click-to-copy");
                ApiElement version = new ApiElement(ApiElement.Kind.METHOD, c[1], "getPlayerVersion",
                        "(Ljava/util/UUID;)I", "no ViaVersion API: no click-to-copy");
                if (getApi.resolve(loader) && version.resolve(loader)) {
                    found = new ApiElement[]{getApi, version};
                    break;
                }
            }
            viaLoader = loader;
            viaElements = found;
            return found;
        }

        @Override
        public boolean otherTranslator() {
            Plugin ps = Bukkit.getPluginManager().getPlugin("ProtocolSupport");
            return ps != null && ps.isEnabled();
        }

        @Override
        public boolean proxy() {
            Boolean p = proxy;
            if (p == null) {
                boolean found;
                try {
                    found = ProxyDetector.detect(Bukkit.getServer(), new File("").getAbsoluteFile(),
                            Bukkit.getLogger()).detected();
                } catch (RuntimeException | LinkageError e) {
                    found = true; // unknown: assume the worst for copy
                }
                proxy = p = found;
            }
            return p;
        }

        @Override
        public boolean server116() {
            Boolean s = server116;
            if (s == null) {
                // feature, not version string: net.md_5.bungee.api.ChatColor.of(String) arrived with 1.16
                server116 = s = ReflectiveApi.BUNGEE_COLOR_OF.resolve(Clickable.class.getClassLoader());
            }
            return s;
        }
    }

    // ------------------------------------------------------------------ the BungeeCord chat API (loaded lazily)

    /**
     * Every direct reference to the chat API lives here, so {@link Clickable} itself loads on a server without it;
     * the first use of this class throws {@link LinkageError} there, which {@link #componentsAvailable()} catches.
     */
    static final class Components {
        private Components() {
        }

        static boolean probe() {
            return TextComponent.class.getName() != null && ClickEvent.Action.RUN_COMMAND != null
                    && HoverEvent.Action.SHOW_TEXT != null && Player.Spigot.class.getName() != null;
        }

        static boolean serverHasCopy() {
            try {
                return ClickEvent.Action.valueOf("COPY_TO_CLIPBOARD") != null;
            } catch (IllegalArgumentException e) {
                return false;
            }
        }

        /**
         * @param parts the parts
         * @param copy  whether copy clicks may be attached for this recipient
         * @return the components of the line (one or more per non-empty part)
         */
        static BaseComponent[] build(Part[] parts, boolean copy) {
            List<BaseComponent> out = new ArrayList<>();
            StringBuilder before = new StringBuilder();
            for (Part part : parts) {
                if (part == null) {
                    continue;
                }
                String legacy = colors(part.text);
                if (legacy.isEmpty()) {
                    continue;
                }
                // fromLegacyText starts every call unformatted; the legacy line carries colours across parts
                String carried = ChatColor.getLastColors(before.toString());
                before.append(legacy);
                BaseComponent[] pieces = TextComponent.fromLegacyText(carried + legacy);
                Click kind = effectiveClick(part, copy);
                ClickEvent.Action action = kind == null ? null : action(kind);
                ClickEvent click = action == null ? null : new ClickEvent(action, part.value);
                HoverEvent hover = part.hover == null ? null
                        : new HoverEvent(HoverEvent.Action.SHOW_TEXT, TextComponent.fromLegacyText(colors(part.hover)));
                for (BaseComponent c : pieces) {
                    if (part.click != null) {
                        // explicit click, or a degraded copy/url: also clears a URL fromLegacyText may have linked
                        c.setClickEvent(click);
                    }
                    if (hover != null) {
                        c.setHoverEvent(hover);
                    }
                    out.add(c);
                }
            }
            if (out.isEmpty()) {
                out.add(new TextComponent(""));
            }
            return out.toArray(new BaseComponent[0]);
        }

        /** @return the server's action for {@code kind}, or null when it has none */
        private static ClickEvent.Action action(Click kind) {
            switch (kind) {
                case RUN:
                    return ClickEvent.Action.RUN_COMMAND;
                case SUGGEST:
                    return ClickEvent.Action.SUGGEST_COMMAND;
                case URL:
                    return ClickEvent.Action.OPEN_URL;
                case COPY:
                    try {
                        return ClickEvent.Action.valueOf("COPY_TO_CLIPBOARD");
                    } catch (IllegalArgumentException e) {
                        return null; // no copy on this server: plain text, never another action
                    }
                default:
                    throw new IllegalArgumentException(String.valueOf(kind));
            }
        }
    }
}

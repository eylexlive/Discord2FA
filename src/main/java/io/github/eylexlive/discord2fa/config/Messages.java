package io.github.eylexlive.discord2fa.config;

import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.compat.Colors;
import io.github.eylexlive.discord2fa.core.Placeholders;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Message lookup with placeholders and colour codes (spec amendment A4: the texts live in {@code config.yml}, under
 * the Discord2FA 3 paths and {@code v4-messages:}; see {@link MessageKeys}). Immutable snapshot; a reload creates a
 * new instance, and components hold a {@code Supplier<Messages>}.
 *
 * <p>Rendering rules:
 * <ul>
 *   <li>{@code %nl%} (the v3 line break) and {@code \n} both start a new line; they are converted in the template
 *       before any value is inserted, so a value can never add lines.</li>
 *   <li>{@link #get}: replaces {@code %prefix%} with the optional {@code messages.prefix} text (not in the bundled
 *       file; empty when absent), translates {@code &} colour codes (and {@code &#RRGGBB} when constructed with
 *       {@code hexColors}, else those are removed) <b>in the template only</b>, then inserts placeholder values
 *       literally after sanitising them: the section sign {@code §} is removed and line breaks become spaces. A
 *       player- or Discord-controlled value (e.g. {@code %discord_name%}) can therefore never inject colour codes,
 *       extra lines or further placeholders.</li>
 *   <li>v3 placeholder names are filled from the v4 names callers pass ({@link #V3_ALIASES}): {@code %attempts%} →
 *       {@code %rights%}, {@code %left%}; {@code %discord%} → {@code %id%}; {@code %seconds%} → {@code %countdown%}.
 *       A name the caller passes itself is never overwritten.</li>
 *   <li>{@link #plain}: placeholders and line breaks only, no colour translation, no prefix (Discord texts).</li>
 *   <li>A missing key renders as {@code [missing message: <key>]} (never null, never throws).</li>
 *   <li>An empty value means "message disabled": {@link #send} sends nothing.</li>
 * </ul>
 * Thread-safe (immutable); {@link #send} itself must run on the server thread like any Bukkit call.
 *
 * <p>Loading ({@link #load}) reads {@code config.yml} and never writes it: missing texts are added to the file by
 * {@link ConfigMigrator} (the only writer), and anything missing or unreadable is taken from the bundled file in
 * memory. Charset: UTF-8 through {@link YamlFiles} only (on 1.8.8 Bukkit's own {@code load(File)} uses the platform
 * charset).
 */
public final class Messages {

    private final String language;
    private final Map<String, String> values;
    private final boolean hexColors;

    /** The v3 placeholder names filled from the v4 names (A4 item 2). */
    static final String[][] V3_ALIASES = {
            {"attempts", "rights"}, {"attempts", "left"}, {"discord", "id"}, {"seconds", "countdown"}};

    /**
     * Same as {@code Messages(language, values, false)}: {@code &#RRGGBB} codes are removed (safe on every
     * version).
     *
     * @param language language code ({@code en}, {@code tr})
     * @param values   flat map key → template (keys as in {@link MessageKeys}); copied
     */
    public Messages(String language, Map<String, String> values) {
        this(language, values, false);
    }

    /**
     * @param language  language code ({@code en}, {@code tr})
     * @param values    flat map key → template (keys as in {@link MessageKeys}); copied
     * @param hexColors {@code platform.has(Capability.HEX_COLORS)}: translate {@code &#RRGGBB} in templates
     *                  (matrix: absent 1.12.2, present 1.16.5); when false they are removed (spec A1.3, {@link Colors#translateHex})
     */
    public Messages(String language, Map<String, String> values, boolean hexColors) {
        this.language = Objects.requireNonNull(language, "language");
        this.values = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(values, "values")));
        this.hexColors = hexColors;
    }

    /**
     * Loads the texts from {@code config.yml} in the data folder (after {@link ConfigMigrator} ran); a text that is
     * missing or unreadable there comes from the bundled {@code config.yml}. Never writes. Package D implements this.
     *
     * @param dataFolder plugin data folder
     * @param plugin     plugin, for {@code getResource}
     * @param logger     warnings (invalid YAML, a section where a text is expected → bundled text)
     * @param hexColors  {@code platform.has(Capability.HEX_COLORS)}: translate {@code &#RRGGBB} instead of removing it
     * @return the loaded messages, never null
     */
    public static Messages load(File dataFolder, org.bukkit.plugin.Plugin plugin, Logger logger, boolean hexColors) {
        // package D: reading and fallbacks live in MessagesLoader (never throws on user input)
        return MessagesLoader.load(dataFolder, plugin == null ? null : plugin::getResource, logger, hexColors);
    }

    /** @return language code of this snapshot */
    public String language() {
        return language;
    }

    /** @return true if the key exists */
    public boolean has(String key) {
        return values.containsKey(key);
    }

    /**
     * @param key message key
     * @return the raw template as stored, or {@code [missing message: key]}
     */
    public String raw(String key) {
        String v = values.get(key);
        return v == null ? "[missing message: " + key + "]" : v;
    }

    /**
     * In-game text: prefix, colours, placeholders (see class doc).
     *
     * @param key          message key ({@link MessageKeys})
     * @param placeholders alternating names (without %) and values
     * @return rendered text, may contain {@code \n}
     */
    public String get(String key, String... placeholders) {
        String template = lineBreaks(raw(key));
        String prefix = lineBreaks(values.getOrDefault(MessageKeys.PREFIX, "")).replace("\n", "");
        template = Placeholders.apply(template, "prefix", prefix);
        template = ChatColor.translateAlternateColorCodes('&', Colors.translateHex(template, hexColors));
        return Placeholders.apply(template, sanitizeValues(withV3Names(placeholders)));
    }

    /** {@code %nl%} (v3) → line break, in a template only. */
    private static String lineBreaks(String template) {
        return template.replace("%nl%", "\n");
    }

    /** @return the pairs plus the v3 names of {@link #V3_ALIASES} that the caller did not pass itself */
    static String[] withV3Names(String[] placeholders) {
        if (placeholders == null || placeholders.length < 2 || placeholders.length % 2 != 0) {
            return placeholders;
        }
        List<String> out = new ArrayList<>(java.util.Arrays.asList(placeholders));
        for (String[] alias : V3_ALIASES) {
            if (indexOfName(out, alias[1]) >= 0) {
                continue;
            }
            int i = indexOfName(out, alias[0]);
            if (i >= 0) {
                String value = out.get(i + 1);
                out.add(alias[1]);
                out.add(value);
            }
        }
        return out.toArray(new String[0]);
    }

    private static int indexOfName(List<String> pairs, String name) {
        for (int i = 0; i + 1 < pairs.size(); i += 2) {
            if (name.equals(pairs.get(i))) {
                return i;
            }
        }
        return -1;
    }

    private static String[] sanitizeValues(String[] placeholders) {
        if (placeholders == null || placeholders.length == 0) {
            return placeholders;
        }
        String[] out = placeholders.clone();
        for (int i = 1; i < out.length; i += 2) {
            String v = out[i];
            if (v != null) {
                out[i] = v.replace("\u00A7", "").replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ');
            }
        }
        return out;
    }

    /**
     * Discord text: placeholders only.
     *
     * @param key          message key ({@code discord.*})
     * @param placeholders alternating names and values
     * @return rendered text
     */
    public String plain(String key, String... placeholders) {
        return Placeholders.apply(lineBreaks(raw(key)), withV3Names(placeholders));
    }

    /**
     * @param key          message key
     * @param placeholders alternating names and values
     * @return {@link #get} split into lines (trailing empty lines dropped, as v3's {@code split("%nl%")} did);
     * empty list for an empty message
     */
    public List<String> lines(String key, String... placeholders) {
        String text = get(key, placeholders);
        if (text.isEmpty()) {
            return Java8.listOf();
        }
        List<String> out = new ArrayList<>();
        Collections.addAll(out, text.split("\n"));
        return out;
    }

    /**
     * Sends a message line by line. Server thread only.
     *
     * @param to           recipient (player or console)
     * @param key          message key
     * @param placeholders alternating names and values
     */
    public void send(CommandSender to, String key, String... placeholders) {
        for (String line : lines(key, placeholders)) {
            io.github.eylexlive.discord2fa.compat.ChatSpacing.sendLine(to, line); // A6.1: blank line between blocks
        }
    }
}

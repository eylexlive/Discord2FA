package io.github.eylexlive.discord2fa.config;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Text-level YAML editing that keeps every comment and every untouched byte of the edited file (package D). Used by
 * {@link ConfigMigrator} because {@code saveToString} keeps only the header comment on 1.8.8-1.16.5 (P.md section 4
 * rule 8). Bukkit-free apart from reading a parsed {@link ConfigurationSection} for {@link #leaves}.
 *
 * <p>The helper understands the block-style YAML the plugin ships (nested mappings, scalars, flow lists, block
 * lists, quoted and block scalars spanning lines). It never guesses: when it cannot locate a section in the text
 * (flow mappings, exotic layouts) it reports the key as skipped instead of inserting it in the wrong place. Callers
 * always re-parse the result and compare it with the expected values before writing anything.
 */
final class YamlText {

    private YamlText() {
    }

    /** key line: indent, key token (plain or quoted), rest after the colon */
    private static final Pattern KEY_LINE = Pattern.compile(
            "^( *)(\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^']|'')*'|[^\\s#'\"\\-?:,\\[\\]{}|>!&*%@`][^#]*?|-[^\\s#][^#]*?)"
                    + "[ \\t]*:(?:[ \\t]+(.*))?$");
    private static final Pattern BLOCK_SCALAR = Pattern.compile("^[|>][-+0-9]*[ \\t]*(#.*)?$");
    private static final int DEFAULT_UNIT = 2;
    private static final Pattern EOL = Pattern.compile("\r\n|\n|\r");

    // ------------------------------------------------------------------ text model

    /**
     * The lines of a text, each with its own line separator, so that {@link #text()} gives back the original bytes
     * for every line that was not edited (mixed separators and a missing final newline included; A4: an owner's
     * file must stay byte for byte the same except for appended keys). New lines get the file's most common
     * separator.
     */
    static final class Doc {
        final List<String> lines;
        final List<String> seps;
        final String eol;

        Doc(List<String> lines, List<String> seps, String eol) {
            this.lines = lines;
            this.seps = seps;
            this.eol = eol;
        }

        static Doc of(String text) {
            List<String> lines = new ArrayList<>();
            List<String> seps = new ArrayList<>();
            Matcher m = EOL.matcher(text);
            int pos = 0;
            int crlf = 0;
            int lf = 0;
            int cr = 0;
            while (m.find()) {
                lines.add(text.substring(pos, m.start()));
                String sep = m.group();
                seps.add(sep);
                if (sep.equals("\r\n")) {
                    crlf++;
                } else if (sep.equals("\n")) {
                    lf++;
                } else {
                    cr++;
                }
                pos = m.end();
            }
            if (pos < text.length()) {
                lines.add(text.substring(pos));
                seps.add("");
            }
            String eol = crlf > lf && crlf >= cr ? "\r\n" : cr > lf && cr > crlf ? "\r" : "\n";
            return new Doc(lines, seps, eol);
        }

        /** Inserts lines before index {@code at} ({@code at == size} appends; a last line without separator gets one). */
        void insert(int at, List<String> block) {
            if (block.isEmpty()) {
                return;
            }
            if (at == lines.size() && at > 0 && seps.get(at - 1).isEmpty()) {
                seps.set(at - 1, eol);
            }
            List<String> newSeps = new ArrayList<>();
            for (int i = 0; i < block.size(); i++) {
                newSeps.add(eol);
            }
            lines.addAll(at, block);
            seps.addAll(at, newSeps);
        }

        void remove(int index) {
            lines.remove(index);
            seps.remove(index);
        }

        String text() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < lines.size(); i++) {
                sb.append(lines.get(i)).append(seps.get(i));
            }
            return sb.toString();
        }
    }

    /** One mapping key found in the text. */
    static final class Node {
        final String key;
        final String keyToken;
        final int indent;
        final int line;
        /** last line of this key's own value (scalar continuation, list items, block scalar) */
        int ownLast;
        final List<Node> children = new ArrayList<>();
        final boolean emptyValue;

        Node(String key, String keyToken, int indent, int line, boolean emptyValue) {
            this.key = key;
            this.keyToken = keyToken;
            this.indent = indent;
            this.line = line;
            this.ownLast = line;
            this.emptyValue = emptyValue;
        }

        /** @return last non-blank, non-comment line of this key's whole subtree */
        int last() {
            int last = ownLast;
            for (Node c : children) {
                last = Math.max(last, c.last());
            }
            return last;
        }

        Node child(String name) {
            for (Node c : children) {
                if (c.key.equals(name)) {
                    return c;
                }
            }
            return null;
        }
    }

    static int indentOf(String line) {
        int i = 0;
        while (i < line.length() && line.charAt(i) == ' ') {
            i++;
        }
        return i;
    }

    private static boolean isBlank(String line) {
        return line.trim().isEmpty();
    }

    private static boolean isComment(String line) {
        return line.trim().startsWith("#");
    }

    private static boolean isListItem(String line) {
        String t = line.trim();
        return t.equals("-") || t.startsWith("- ") || t.startsWith("-\t");
    }

    private static String unquoteKey(String token) {
        if (token.length() >= 2 && token.startsWith("'") && token.endsWith("'")) {
            return token.substring(1, token.length() - 1).replace("''", "'");
        }
        if (token.length() >= 2 && token.startsWith("\"") && token.endsWith("\"")) {
            return token.substring(1, token.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
        }
        return token.trim();
    }

    /** @return index of the last line of a value that starts on line {@code start} with text {@code value} */
    private static int valueEnd(List<String> lines, int start, String value, int keyIndent) {
        String v = value == null ? "" : value.trim();
        if (v.isEmpty() || v.startsWith("#")) {
            return start;
        }
        if (BLOCK_SCALAR.matcher(v).matches()) {
            int end = start;
            for (int j = start + 1; j < lines.size(); j++) {
                String l = lines.get(j);
                if (isBlank(l)) {
                    continue;
                }
                if (indentOf(l) > keyIndent) {
                    end = j;
                } else {
                    break;
                }
            }
            return end;
        }
        char first = v.charAt(0);
        if (first == '\'' || first == '"') {
            QuoteState q = new QuoteState(first);
            q.feed(v.substring(1));
            int j = start;
            while (q.open && j + 1 < lines.size()) {
                j++;
                q.feed(lines.get(j));
            }
            return j;
        }
        if (first == '[' || first == '{') {
            FlowState f = new FlowState();
            f.feed(v);
            int j = start;
            while (f.depth > 0 && j + 1 < lines.size()) {
                j++;
                f.feed(lines.get(j));
            }
            return j;
        }
        // plain multi-line scalar: following non-blank lines indented deeper than the key
        int end = start;
        for (int j = start + 1; j < lines.size(); j++) {
            String l = lines.get(j);
            if (isBlank(l) || isComment(l) || indentOf(l) <= keyIndent) {
                break;
            }
            end = j;
        }
        return end;
    }

    /** Tracks whether a quoted scalar is still open across lines. */
    private static final class QuoteState {
        final char quote;
        boolean open = true;

        QuoteState(char quote) {
            this.quote = quote;
        }

        void feed(String s) {
            for (int i = 0; i < s.length() && open; i++) {
                char c = s.charAt(i);
                if (quote == '"' && c == '\\') {
                    i++;
                } else if (c == quote) {
                    if (quote == '\'' && i + 1 < s.length() && s.charAt(i + 1) == '\'') {
                        i++;
                    } else {
                        open = false;
                    }
                }
            }
        }
    }

    /** Tracks bracket depth of a flow collection across lines (quotes respected). */
    private static final class FlowState {
        int depth;
        char quote;

        void feed(String s) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (quote != 0) {
                    if (quote == '"' && c == '\\') {
                        i++;
                    } else if (c == quote) {
                        if (quote == '\'' && i + 1 < s.length() && s.charAt(i + 1) == '\'') {
                            i++;
                        } else {
                            quote = 0;
                        }
                    }
                } else if (c == '\'' || c == '"') {
                    quote = c;
                } else if (c == '[' || c == '{') {
                    depth++;
                } else if (c == ']' || c == '}') {
                    depth--;
                } else if (c == '#' && depth <= 0) {
                    return;
                }
            }
        }
    }

    /**
     * Parses the mapping structure of {@code lines}.
     *
     * @return a synthetic root node (indent -1) whose children are the top-level keys
     */
    static Node parse(List<String> lines) {
        Node root = new Node("", "", -1, -1, true);
        List<Node> stack = new ArrayList<>();
        stack.add(root);
        int i = 0;
        while (i < lines.size()) {
            String line = lines.get(i);
            if (isBlank(line) || isComment(line) || line.startsWith("---") || line.startsWith("...")) {
                i++;
                continue;
            }
            int indent = indentOf(line);
            if (isListItem(line)) {
                while (stack.size() > 1 && stack.get(stack.size() - 1).indent > indent) {
                    stack.remove(stack.size() - 1);
                }
                Node owner = stack.get(stack.size() - 1);
                String rest = line.trim().substring(1).trim();
                int end = valueEnd(lines, i, rest, indent);
                // nested content of the item (deeper indented lines)
                for (int j = end + 1; j < lines.size(); j++) {
                    String l = lines.get(j);
                    if (isBlank(l) || isComment(l)) {
                        continue;
                    }
                    if (indentOf(l) > indent) {
                        end = j;
                    } else {
                        break;
                    }
                }
                if (owner != root) {
                    owner.ownLast = Math.max(owner.ownLast, end);
                }
                i = end + 1;
                continue;
            }
            Matcher m = KEY_LINE.matcher(line);
            if (!m.matches()) {
                // unknown content (e.g. a stray continuation): attach to the innermost open key
                Node owner = stack.get(stack.size() - 1);
                if (owner != root) {
                    owner.ownLast = Math.max(owner.ownLast, i);
                }
                i++;
                continue;
            }
            while (stack.size() > 1 && stack.get(stack.size() - 1).indent >= indent) {
                stack.remove(stack.size() - 1);
            }
            Node parent = stack.get(stack.size() - 1);
            String token = m.group(2).trim();
            String value = m.group(3);
            boolean empty = value == null || value.trim().isEmpty() || value.trim().startsWith("#");
            Node node = new Node(unquoteKey(token), token, indent, i, empty);
            if (parent.child(node.key) == null) {
                parent.children.add(node);
            }
            int end = valueEnd(lines, i, value, indent);
            node.ownLast = end;
            if (empty) {
                stack.add(node);
            }
            i = end + 1;
        }
        return root;
    }

    static Node find(Node root, String path) {
        Node n = root;
        for (String seg : path.split("\\.")) {
            n = n.child(seg);
            if (n == null) {
                return null;
            }
        }
        return n;
    }

    /** @return the most common positive indentation step of the file, or 2 */
    static int indentUnit(Node root) {
        Map<Integer, Integer> counts = new LinkedHashMap<>();
        countSteps(root, counts);
        int best = DEFAULT_UNIT;
        int bestCount = 0;
        for (Map.Entry<Integer, Integer> e : counts.entrySet()) {
            if (e.getValue() > bestCount) {
                best = e.getKey();
                bestCount = e.getValue();
            }
        }
        return best;
    }

    private static void countSteps(Node n, Map<Integer, Integer> counts) {
        for (Node c : n.children) {
            if (n.indent >= 0 && c.indent > n.indent) {
                Integer k = c.indent - n.indent;
                counts.put(k, counts.containsKey(k) ? counts.get(k) + 1 : 1);
            }
            countSteps(c, counts);
        }
    }

    // ------------------------------------------------------------------ leaves

    /**
     * @param section parsed configuration
     * @return every leaf (non-section value, lists included) by dotted path, in file order
     */
    static Map<String, Object> leaves(ConfigurationSection section) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : section.getKeys(true)) {
            if (!section.isConfigurationSection(key)) {
                out.put(key, section.get(key));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ insertion of missing keys

    /** Result of {@link #insertMissing}. */
    static final class Merge {
        final String text;
        /** highest missing paths that were inserted (whole blocks) */
        final List<String> inserted;
        /** missing leaves that could not be inserted (type conflict or layout not understood) */
        final List<String> skipped;

        Merge(String text, List<String> inserted, List<String> skipped) {
            this.text = text;
            this.inserted = inserted;
            this.skipped = skipped;
        }
    }

    /**
     * Inserts, as text, every leaf of {@code bundled} that {@code user} lacks. For each missing leaf the highest
     * missing ancestor is copied from the bundled text as a whole block (with the comment lines directly above it)
     * to the end of its parent section in the user's text, re-indented to the user's layout.
     *
     * @param userText    the user's file
     * @param user        the user's file, parsed
     * @param bundledText the bundled default
     * @param bundled     the bundled default, parsed
     * @return the new text (same as {@code userText} when nothing was inserted)
     */
    static Merge insertMissing(String userText, ConfigurationSection user, String bundledText,
                               ConfigurationSection bundled) {
        return insertMissing(userText, user, bundledText, bundled, Collections.<String, String>emptyMap());
    }

    /**
     * As {@link #insertMissing(String, ConfigurationSection, String, ConfigurationSection)}, but a leaf whose old
     * spelling ({@code aliases}: new path → old path) is present counts as present (A4.1: {@code code-lenght}).
     */
    static Merge insertMissing(String userText, ConfigurationSection user, String bundledText,
                               ConfigurationSection bundled, Map<String, String> aliases) {
        Set<String> tops = new LinkedHashSet<>();
        List<String> skipped = new ArrayList<>();
        Node userRoot = parse(Doc.of(userText).lines);
        for (String leaf : leaves(bundled).keySet()) {
            if (user.contains(leaf)) {
                continue;
            }
            String old = aliases.get(leaf);
            if (old != null && (user.contains(old) || find(userRoot, old) != null)) {
                continue;
            }
            if (presentInText(userRoot, leaf)) {
                // A4 fix pass M3: the key (or a section above it) is in the file but has no value ("kick-message:",
                // "password:"); Bukkit drops such keys when it parses, but the owner wrote them: never replaced,
                // the default is used in memory only
                continue;
            }
            String top = topMissing(user, leaf);
            if (top == null) {
                skipped.add(leaf);
            } else {
                tops.add(top);
            }
        }
        if (tops.isEmpty()) {
            return new Merge(userText, Collections.<String>emptyList(), skipped);
        }
        Doc doc = Doc.of(userText);
        List<String> bundledLines = Doc.of(bundledText).lines;
        Node bundledRoot = parse(bundledLines);
        List<String> inserted = new ArrayList<>();
        for (String top : tops) {
            Node src = find(bundledRoot, top);
            if (src == null || !insertBlock(doc, top, bundledLines, src)) {
                for (String leaf : leaves(bundled).keySet()) {
                    if (leaf.equals(top) || leaf.startsWith(top + ".")) {
                        skipped.add(leaf);
                    }
                }
                continue;
            }
            inserted.add(top);
        }
        return new Merge(inserted.isEmpty() ? userText : doc.text(), inserted, skipped);
    }

    /** @return true if {@code path} or one of its ancestors is a key in the text (whatever its value) */
    private static boolean presentInText(Node root, String path) {
        Node n = root;
        for (String seg : path.split("\\.")) {
            n = n.child(seg);
            if (n == null) {
                return false;
            }
            if (n.emptyValue && n.children.isEmpty()) {
                return true; // "key:" with nothing below it: an empty value or an empty section, both the owner's
            }
        }
        return true;
    }

    /** @return the shortest prefix of {@code leaf} absent from {@code user} whose parent is a section, or null */
    private static String topMissing(ConfigurationSection user, String leaf) {
        String[] segs = leaf.split("\\.");
        StringBuilder path = new StringBuilder();
        for (int i = 0; i < segs.length; i++) {
            String parent = path.toString();
            if (i > 0) {
                path.append('.');
            }
            path.append(segs[i]);
            String p = path.toString();
            if (!user.contains(p)) {
                return parent.isEmpty() || user.isConfigurationSection(parent) ? p : null;
            }
            if (i < segs.length - 1 && !user.isConfigurationSection(p)) {
                return null; // a scalar where the default has a section: keep the user's value
            }
        }
        return null;
    }

    private static boolean insertBlock(Doc doc, String path, List<String> srcLines, Node src) {
        Node root = parse(doc.lines);
        int dot = path.lastIndexOf('.');
        Node parent = dot < 0 ? root : find(root, path.substring(0, dot));
        if (parent == null || (parent != root && !parent.emptyValue)) {
            return false;
        }
        String name = dot < 0 ? path : path.substring(dot + 1);
        Node existing = parent.child(name);
        int targetIndent;
        if (existing != null) {
            targetIndent = existing.indent;
        } else if (!parent.children.isEmpty()) {
            targetIndent = parent.children.get(0).indent;
        } else {
            targetIndent = parent == root ? 0 : parent.indent + indentUnit(root);
        }
        int from = src.line;
        if (existing == null) {
            while (from > 0 && isComment(srcLines.get(from - 1))) {
                from--;
            }
        }
        int to = src.last();
        int delta = targetIndent - src.indent;
        List<String> block = new ArrayList<>();
        for (int i = from; i <= to; i++) {
            block.add(reindent(srcLines.get(i), delta));
        }
        if (existing != null) {
            // never replace an existing line (A4 fix pass M3); insertMissing does not ask for such keys any more
            return false;
        }
        int at;
        if (parent == root) {
            at = doc.lines.size();
            if (at > 0 && !isBlank(doc.lines.get(at - 1))) {
                block.add(0, "");
            }
        } else {
            at = parent.last() + 1;
        }
        doc.insert(at, block);
        return true;
    }

    private static String reindent(String line, int delta) {
        if (isBlank(line)) {
            return "";
        }
        if (delta >= 0) {
            StringBuilder sb = new StringBuilder(line.length() + delta);
            for (int i = 0; i < delta; i++) {
                sb.append(' ');
            }
            return sb.append(line).toString();
        }
        int remove = Math.min(-delta, indentOf(line));
        return line.substring(remove);
    }

    // ------------------------------------------------------------------ value replacement (migration)

    /**
     * Replaces the value of an existing leaf key in place (the key line keeps its indentation and key token; lines
     * belonging to the old value are removed; comment lines are kept).
     *
     * @param text     YAML text
     * @param path     dotted path of an existing key
     * @param rendered the new value as YAML ({@link #render})
     * @return the new text, or null if the key is not found as a leaf in the text
     */
    static String setValue(String text, String path, String rendered) {
        Doc doc = Doc.of(text);
        Node n = find(parse(doc.lines), path);
        if (n == null || !n.children.isEmpty()) {
            return null;
        }
        String indent = doc.lines.get(n.line).substring(0, n.indent);
        int last = n.last();
        for (int i = last; i > n.line; i--) {
            if (!isComment(doc.lines.get(i))) {
                doc.remove(i);
            }
        }
        doc.lines.set(n.line, indent + n.keyToken + ": " + rendered);
        return doc.text();
    }

    /**
     * @param value String, Boolean, Number or a List of those
     * @return a one-line YAML rendering (single-quoted strings; double-quoted with escapes for control characters)
     */
    static String render(Object value) {
        if (value == null) {
            return "''";
        }
        if (value instanceof Boolean || value instanceof Integer || value instanceof Long) {
            return value.toString();
        }
        if (value instanceof List<?>) {
            StringBuilder sb = new StringBuilder("[");
            boolean first = true;
            for (Object o : (List<?>) value) {
                if (!first) {
                    sb.append(", ");
                }
                first = false;
                sb.append(render(o));
            }
            return sb.append(']').toString();
        }
        String s = value.toString();
        boolean control = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F || c == '\u0085' || c == ' ' || c == ' ') {
                control = true;
                break;
            }
        }
        if (!control) {
            return "'" + s.replace("'", "''") + "'";
        }
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\':
                    sb.append("\\\\");
                    break;
                case '"':
                    sb.append("\\\"");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                default:
                    if (c < 0x20 || c == 0x7F || c == '\u0085' || c == ' ' || c == ' ') {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.append('"').toString();
    }

    // ------------------------------------------------------------------ verification

    /**
     * @param before   leaves of the file before the edit
     * @param after    the file after the edit, parsed
     * @param expected leaves that must be present after the edit with these values (may be empty)
     * @return null if every leaf of {@code before} is unchanged and every expected leaf is present with its value;
     * else a short description of the first difference (no values, they may be secrets)
     */
    static String verify(Map<String, Object> before, ConfigurationSection after, Map<String, Object> expected) {
        Map<String, Object> now = leaves(after);
        for (Map.Entry<String, Object> e : before.entrySet()) {
            if (!now.containsKey(e.getKey()) || !Objects.equals(normalize(e.getValue()), normalize(now.get(e.getKey())))) {
                return "existing key changed: " + e.getKey();
            }
        }
        for (Map.Entry<String, Object> e : expected.entrySet()) {
            if (!now.containsKey(e.getKey()) || !Objects.equals(normalize(e.getValue()), normalize(now.get(e.getKey())))) {
                return "key not written as expected: " + e.getKey();
            }
        }
        return null;
    }

    private static Object normalize(Object v) {
        if (v instanceof Number && !(v instanceof Double) && !(v instanceof Float)) {
            return ((Number) v).longValue();
        }
        if (v instanceof List<?>) {
            List<Object> out = new ArrayList<>();
            for (Object o : (List<?>) v) {
                out.add(normalize(o));
            }
            return out;
        }
        return v;
    }
}

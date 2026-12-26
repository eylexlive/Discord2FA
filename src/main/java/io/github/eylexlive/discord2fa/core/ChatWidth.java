package io.github.eylexlive.discord2fa.core;

/**
 * A7.1: the width of a chat line in pixels of the default Minecraft font (glyph width + 1 px spacing, as Bukkit's
 * {@code MinecraftFont}, checked against it in {@code ChatWidthTest}); bold adds 1 px per character. Characters
 * outside printable ASCII count {@value #OTHER} px: the default font draws most of them 8 px wide plus spacing
 * (the unicode fallback, CJK), so names are cut conservatively. {@code §} codes take no space. Used to cut untrusted
 * names so that a line with a button stays within the 320 px default chat width. No Bukkit or JDA imports.
 */
public final class ChatWidth {

    /** Width of the default chat window (chat width 1.0, GUI scale independent). */
    public static final int CHAT = 320;
    /** Assumed advance of a character outside printable ASCII. */
    public static final int OTHER = 9;

    private ChatWidth() {
    }

    /** @return the advance of {@code c} (not bold) */
    public static int advance(char c) {
        if (c < 32 || c > 126) {
            return Character.isLowSurrogate(c) ? 0 : OTHER;
        }
        switch (c) {
            case ' ':
                return 4;
            case '!': case '\'': case ',': case '.': case ':': case ';': case 'i': case '|':
                return c == '\'' ? 3 : 2;
            case '`': case 'l':
                return 3;
            case 'I': case '[': case ']': case 't':
                return 4;
            case '"': case '(': case ')': case '*': case '<': case '>': case 'f': case 'k': case '{': case '}':
                return 5;
            case '@': case '~':
                return 7;
            default:
                return 6;
        }
    }

    /**
     * @param line a line with {@code §} codes ({@code §l} turns bold on, a colour or {@code §r} turns it off)
     * @return its width in pixels
     */
    public static int of(String line) {
        return of(line, false);
    }

    /**
     * @param line     text
     * @param boldBase whether the text starts bold
     * @return width in pixels
     */
    public static int of(String line, boolean boldBase) {
        if (line == null) {
            return 0;
        }
        boolean bold = boldBase;
        int w = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '§' && i + 1 < line.length()) {
                char code = Character.toLowerCase(line.charAt(++i));
                if (code == 'l') {
                    bold = true;
                } else if ((code >= '0' && code <= '9') || (code >= 'a' && code <= 'f') || code == 'r' || code == 'x') {
                    bold = false;
                }
                continue;
            }
            int a = advance(c);
            w += a + (bold && a > 0 ? 1 : 0);
        }
        return w;
    }
}

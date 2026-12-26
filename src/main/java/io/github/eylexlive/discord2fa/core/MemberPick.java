package io.github.eylexlive.discord2fa.core;

import io.github.eylexlive.discord2fa.discord.MemberSearch;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * A7.1.2: what {@code addToVerifyList <player> <discord name>} does with the members a search returned. Pure (no
 * Bukkit, no JDA), so every rule is unit tested.
 *
 * <ul>
 *   <li>The query: an optional leading {@code @} is ignored, white space trimmed; at least {@value #MIN_QUERY} and at
 *       most {@value #MAX_QUERY} characters, no control characters.</li>
 *   <li>Bots are dropped; a member found in several servers is one candidate (by user id), with every server name and
 *       the OLDEST join (an account that is old in one server is not a new account).</li>
 *   <li>Match class per candidate: {@link Match#EXACT_USERNAME} (username equals the query ignoring case),
 *       {@link Match#USERNAME_PREFIX}, else {@link Match#NAME_ONLY} (only the nickname or display name matched:
 *       the realistic impersonation, marked in the list).</li>
 *   <li>Exactly one exact username match → linked directly ({@link Result#exact()}); usernames are unique on
 *       Discord, so there is at most one. Otherwise a list: exact first, then username prefix, then name-only, each
 *       by username; at most {@value #MAX_LIST}.</li>
 *   <li>"New member": joined every server it was found in less than {@link #NEW_MEMBER_MILLIS} ago.</li>
 * </ul>
 */
public final class MemberPick {

    /** Shortest query (Discord searches by prefix; one letter would list half the server). */
    public static final int MIN_QUERY = 2;
    /** Longest query (Discord usernames have at most 32 characters, nicknames 32). */
    public static final int MAX_QUERY = 32;
    /** Longest pick list. */
    public static final int MAX_LIST = 8;
    /** Members asked from Discord per server (more than shown, so ranking can put exact matches first). */
    public static final int SEARCH_LIMIT = 100;
    /** A member who joined less than this ago is tagged "new" (A7.1.2: 7 days). */
    public static final long NEW_MEMBER_MILLIS = 7L * 24L * 60L * 60L * 1000L;

    /** How a candidate matched. */
    public enum Match {
        EXACT_USERNAME, USERNAME_PREFIX, NAME_ONLY
    }

    /** One de-duplicated, still unsanitised candidate (sanitise when showing: {@link SafeText}). */
    public static final class Candidate {
        private final String userId;
        private final String username;
        private final String displayName;
        private final List<String> servers;
        private final Match match;
        private final boolean newMember;

        Candidate(String userId, String username, String displayName, List<String> servers, Match match,
                  boolean newMember) {
            this.userId = userId;
            this.username = username;
            this.displayName = displayName;
            this.servers = Collections.unmodifiableList(servers);
            this.match = match;
            this.newMember = newMember;
        }

        public String userId() {
            return userId;
        }

        /** @return the username made safe ({@link SafeText#username}) */
        public String username() {
            return username;
        }

        /** @return the nickname (first server where one is set) or else the display name, raw; may be null */
        public String displayName() {
            return displayName;
        }

        /** @return the server names, raw, in the order found */
        public List<String> servers() {
            return servers;
        }

        public Match match() {
            return match;
        }

        public boolean newMember() {
            return newMember;
        }

        @Override
        public String toString() {
            return "Candidate[" + userId + ", " + match + ", new=" + newMember + "]";
        }
    }

    /** Ranking result. */
    public static final class Result {
        private final List<Candidate> shown;
        private final int total;
        private final Candidate exact;

        Result(List<Candidate> shown, int total, Candidate exact) {
            this.shown = Collections.unmodifiableList(shown);
            this.total = total;
            this.exact = exact;
        }

        /** @return at most {@value #MAX_LIST} candidates in list order */
        public List<Candidate> shown() {
            return shown;
        }

        /** @return how many candidates there were before the cut */
        public int total() {
            return total;
        }

        /** @return the one member whose username equals the query, or null */
        public Candidate exact() {
            return exact;
        }
    }

    private MemberPick() {
    }

    /**
     * @param raw the typed text (may start with {@code @})
     * @return the query to send, or null when it is too short, too long or has control characters
     */
    public static String query(String raw) {
        if (raw == null) {
            return null;
        }
        String q = raw.trim();
        if (q.startsWith("@")) {
            q = q.substring(1).trim();
        }
        if (q.length() < MIN_QUERY || q.length() > MAX_QUERY) {
            return null;
        }
        for (int i = 0; i < q.length(); i++) {
            char c = q.charAt(i);
            if (Character.isISOControl(c) || c == '§') {
                return null;
            }
        }
        return q;
    }

    /**
     * @param members  raw members (any servers, bots, duplicates)
     * @param query    the query ({@link #query})
     * @param nowMillis current time
     * @return the ranking
     */
    public static Result rank(List<MemberSearch.Member> members, String query, long nowMillis) {
        String q = query == null ? "" : query.toLowerCase(Locale.ROOT);
        Map<String, List<MemberSearch.Member>> byId = new LinkedHashMap<>();
        for (MemberSearch.Member m : members == null ? Collections.<MemberSearch.Member>emptyList() : members) {
            if (m == null || m.bot() || !DiscordIds.isValidSnowflake(m.userId())) {
                continue;
            }
            byId.computeIfAbsent(m.userId(), k -> new ArrayList<>()).add(m);
        }
        List<Candidate> all = new ArrayList<>();
        for (Map.Entry<String, List<MemberSearch.Member>> e : byId.entrySet()) {
            List<MemberSearch.Member> seen = e.getValue();
            String username = "";
            String nick = null;
            String global = null;
            List<String> servers = new ArrayList<>();
            long oldest = Long.MAX_VALUE;
            boolean joinKnown = false;
            for (MemberSearch.Member m : seen) {
                if (username.isEmpty()) {
                    username = SafeText.username(m.username());
                }
                if (nick == null && m.nickname() != null && !m.nickname().trim().isEmpty()) {
                    nick = m.nickname();
                }
                if (global == null && m.globalName() != null && !m.globalName().trim().isEmpty()) {
                    global = m.globalName();
                }
                if (m.serverName() != null && !servers.contains(m.serverName())) {
                    servers.add(m.serverName());
                }
                if (m.joinedAtMillis() > 0) {
                    joinKnown = true;
                    oldest = Math.min(oldest, m.joinedAtMillis());
                }
            }
            Match match = username.equals(q) ? Match.EXACT_USERNAME
                    : !q.isEmpty() && username.startsWith(q) ? Match.USERNAME_PREFIX : Match.NAME_ONLY;
            boolean fresh = joinKnown && nowMillis - oldest < NEW_MEMBER_MILLIS;
            all.add(new Candidate(e.getKey(), username, nick != null ? nick : global, servers, match, fresh));
        }
        all.sort(Comparator.comparing(Candidate::match).thenComparing(Candidate::username)
                .thenComparing(Candidate::userId));
        Candidate exact = null;
        int exacts = 0;
        for (Candidate c : all) {
            if (c.match() == Match.EXACT_USERNAME) {
                exacts++;
                exact = c;
            }
        }
        List<Candidate> shown = new ArrayList<>(all.subList(0, Math.min(MAX_LIST, all.size())));
        return new Result(shown, all.size(), exacts == 1 ? exact : null);
    }

    /**
     * @param candidate a candidate
     * @param userId    an id
     * @return true if it is that member
     */
    public static boolean is(Candidate candidate, String userId) {
        return candidate != null && Objects.equals(candidate.userId(), userId);
    }
}

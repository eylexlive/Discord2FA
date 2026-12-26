package io.github.eylexlive.discord2fa.discord;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * A7.1: result of {@link DiscordGateway#searchMembers}: the raw members Discord returned for a name prefix in every
 * server the bot is in (REST {@code GET /guilds/{id}/members/search}, which needs no gateway intent). The texts are
 * chosen by other people and untrusted; the gateway passes them on unchanged (only trimmed and capped), the command
 * layer sanitises them ({@code core.MemberPick}). No Bukkit or JDA imports.
 */
public final class MemberSearch {

    /** Outcome. */
    public enum Status {
        /** The search ran (members may be empty). */
        OK,
        /** The bot is not connected. */
        BOT_UNAVAILABLE,
        /** The bot is in no Discord server. */
        NO_SERVERS,
        /** Discord did not answer in time or slowed the bot down (rate limit). */
        SLOW,
        /** Anything else (see {@link #detail()} for the console). */
        ERROR
    }

    /** One member of one server, as Discord returned it. */
    public static final class Member {
        private final String userId;
        private final String username;
        private final String globalName;
        private final String nickname;
        private final String serverName;
        private final long joinedAtMillis;
        private final boolean bot;

        /**
         * @param userId         Discord user id (snowflake)
         * @param username       the globally unique username (lower case), may be null if Discord sent none
         * @param globalName     the account's display name, or null
         * @param nickname       the server nickname, or null
         * @param serverName     the server's name, or null
         * @param joinedAtMillis when the member joined that server, 0 = unknown
         * @param bot            whether the account is a bot
         */
        public Member(String userId, String username, String globalName, String nickname, String serverName,
                      long joinedAtMillis, boolean bot) {
            this.userId = Objects.requireNonNull(userId, "userId");
            this.username = username;
            this.globalName = globalName;
            this.nickname = nickname;
            this.serverName = serverName;
            this.joinedAtMillis = joinedAtMillis;
            this.bot = bot;
        }

        public String userId() {
            return userId;
        }

        public String username() {
            return username;
        }

        public String globalName() {
            return globalName;
        }

        public String nickname() {
            return nickname;
        }

        public String serverName() {
            return serverName;
        }

        public long joinedAtMillis() {
            return joinedAtMillis;
        }

        public boolean bot() {
            return bot;
        }

        @Override
        public String toString() {
            return "Member[" + userId + ", bot=" + bot + "]"; // no names: untrusted text stays out of logs
        }
    }

    private final Status status;
    private final List<Member> members;
    private final int servers;
    private final String detail;

    public MemberSearch(Status status, List<Member> members, int servers, String detail) {
        this.status = Objects.requireNonNull(status, "status");
        this.members = members == null ? Collections.<Member>emptyList()
                : Collections.unmodifiableList(new ArrayList<>(members));
        this.servers = Math.max(0, servers);
        this.detail = detail == null ? "" : detail;
    }

    public Status status() {
        return status;
    }

    /** @return every member returned (bots and duplicates across servers included) */
    public List<Member> members() {
        return members;
    }

    /** @return the number of servers the bot is in (that were searched, at most the gateway's cap) */
    public int servers() {
        return servers;
    }

    /** @return a short reason for the console when not OK (never untrusted text) */
    public String detail() {
        return detail;
    }

    /** @return a result without members */
    public static MemberSearch of(Status status, String detail) {
        return new MemberSearch(status, null, 0, detail);
    }

    @Override
    public String toString() {
        return "MemberSearch[" + status + ", members=" + members.size() + ", servers=" + servers + "]";
    }
}

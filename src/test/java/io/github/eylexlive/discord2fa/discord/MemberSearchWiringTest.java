package io.github.eylexlive.discord2fa.discord;

import net.dv8tion.jda.api.requests.Method;
import net.dv8tion.jda.api.requests.Route;
import net.dv8tion.jda.api.utils.data.DataArray;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A7.1: the REST wiring of the member search that can be checked without Discord: the routes (path, method, major
 * parameter, query encoding) and the parsing of Discord's answers. The live call is checked by
 * {@code /discord2fa setup} ("Member search: ...").
 */
class MemberSearchWiringTest {

    @Test
    void theSearchRouteIsTheDocumentedEndpointWithEncodedQueryParameters() {
        Route.CompiledRoute r = JdaGateway.MEMBER_SEARCH.compile("111111111111111111")
                .withQueryParams("query", "big boss&x=1", "limit", "25");
        assertEquals(Method.GET, r.getMethod());
        assertEquals("guilds/111111111111111111/members/search?query=big boss&x=1&limit=25".split("\\?")[0],
                r.getCompiledRoute().split("\\?")[0]);
        String url = r.toHttpUrl(okhttp3.HttpUrl.get("https://discord.com/api/v10/")).toString();
        assertEquals("https://discord.com/api/v10/guilds/111111111111111111/members/search?query=big%20boss%26x%3D1"
                + "&limit=25", url);
        assertTrue(r.getMajorParameters().contains("111111111111111111"), "rate-limit bucket per server (JDA)");
        Route.CompiledRoute guilds = Route.Self.GET_GUILDS.compile();
        assertEquals("users/@me/guilds", guilds.getCompiledRoute());
        assertEquals(Method.GET, guilds.getMethod());
    }

    @Test
    void membersAreParsedWithNicknameDisplayNameJoinTimeAndBotFlag() {
        DataArray a = DataArray.fromJson("[{\"user\":{\"id\":\"100000000000000001\",\"username\":\"alice\","
                + "\"global_name\":\"Alice A\",\"bot\":false},\"nick\":\"Ally\",\"joined_at\":"
                + "\"2024-01-02T03:04:05.123000+00:00\"},"
                + "{\"user\":{\"id\":\"100000000000000002\",\"username\":\"helper\",\"global_name\":null,\"bot\":true},"
                + "\"nick\":null,\"joined_at\":\"2024-01-02T03:04:05+00:00\"},"
                + "{\"nick\":\"no user\"},"
                + "{\"user\":{\"id\":\"not-an-id\",\"username\":\"x\"}}]");
        List<MemberSearch.Member> m = JdaGateway.parseMembers(a, "Main");
        assertEquals(2, m.size(), "entries without a valid user are skipped");
        assertEquals("100000000000000001", m.get(0).userId());
        assertEquals("alice", m.get(0).username());
        assertEquals("Alice A", m.get(0).globalName());
        assertEquals("Ally", m.get(0).nickname());
        assertEquals("Main", m.get(0).serverName());
        assertEquals(1704164645123L, m.get(0).joinedAtMillis());
        assertFalse(m.get(0).bot());
        assertTrue(m.get(1).bot());
        assertEquals(null, m.get(1).globalName());
    }

    @Test
    void guildsAreParsed() {
        List<String[]> g = JdaGateway.parseGuilds(DataArray.fromJson("[{\"id\":\"111111111111111111\",\"name\":"
                + "\"Main\"},{\"id\":\"x\",\"name\":\"bad\"},{\"id\":\"222222222222222222\"}]"));
        assertEquals(2, g.size());
        assertEquals("Main", g.get(0)[1]);
        assertEquals(null, g.get(1)[1]);
    }

    @Test
    void theNotMeButtonIdCarriesOnlyAReference() {
        String id = ButtonIds.notMe("0123456789abcdef0123456789abcdef.abcdef0123456789");
        assertTrue(id.length() <= ButtonIds.MAX_LENGTH);
        ButtonIds.Parsed p = ButtonIds.parse(id).get();
        assertEquals(ButtonIds.Action.NOT_ME, p.action());
        assertEquals("0123456789abcdef0123456789abcdef.abcdef0123456789", p.sessionId());
    }
}

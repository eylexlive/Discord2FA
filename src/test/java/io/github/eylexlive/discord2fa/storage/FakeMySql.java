package io.github.eylexlive.discord2fa.storage;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/**
 * In-memory stand-in for a MySQL database behind a {@link DataSource}, for {@link SqlStorage} tests (no H2 and no
 * MySQL driver are on the classpath, so SQL is never executed by a real engine).
 *
 * <p>It understands exactly the statements {@link SqlStorage} declares as constants, matched by string equality:
 * any other SQL text (for example one with a value concatenated into it) fails with an {@link SQLException}.
 * {@code createStatement} and {@code prepareCall} fail too, so only prepared statements can be used. It records
 * every SQL text, the thread of every connection, statements executed without a query timeout, open
 * connections, and supports transactions (snapshot / restore on rollback) and failure injection.
 */
final class FakeMySql implements DataSource, AutoCloseable {

    /** Player rows by uuid; each row maps column name to value. */
    final Map<String, Map<String, Object>> players = new LinkedHashMap<>();
    /** Backup codes: uuid → pos → hash. */
    final Map<String, TreeMap<Integer, String>> backup = new HashMap<>();
    final Map<String, String> meta = new HashMap<>();
    /** A5.1.1: DiscordSRV link last seen, uuid → discord id. */
    final Map<String, String> discordSrv = new HashMap<>();
    /** A7: per-player facts, uuid → (k → v). */
    final Map<String, TreeMap<String, String>> extra = new HashMap<>();
    /** A7.2: link codes, uuid → row. */
    final Map<String, Map<String, Object>> linkCodes = new LinkedHashMap<>();
    final Set<String> tables = new LinkedHashSet<>();

    final List<String> executed = Collections.synchronizedList(new ArrayList<String>());
    final Set<String> connectionThreads = Collections.synchronizedSet(new LinkedHashSet<String>());
    final List<String> withoutTimeout = Collections.synchronizedList(new ArrayList<String>());
    final AtomicInteger openConnections = new AtomicInteger();
    final AtomicInteger commits = new AtomicInteger();
    final AtomicInteger rollbacks = new AtomicInteger();
    final AtomicBoolean closed = new AtomicBoolean();

    private volatile String failSql;
    private volatile int failSkip;
    private volatile boolean failConnections;
    private volatile CountDownLatch connectionGate;

    /** The next execution of {@code sql} (after skipping {@code skip} executions of it) throws. */
    synchronized void failOn(String sql, int skip) {
        this.failSql = sql;
        this.failSkip = skip;
    }

    void failConnections(boolean fail) {
        this.failConnections = fail;
    }

    /** {@code getConnection()} waits for the latch (at most 10 s). */
    void gateConnections(CountDownLatch gate) {
        this.connectionGate = gate;
    }

    List<String> executedSql() {
        synchronized (executed) {
            return new ArrayList<>(executed);
        }
    }

    // ------------------------------------------------------------------ DataSource

    @Override
    public Connection getConnection() throws SQLException {
        CountDownLatch gate = connectionGate;
        if (gate != null) {
            try {
                gate.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new SQLException("interrupted");
            }
        }
        if (closed.get()) {
            throw new SQLException("pool closed");
        }
        if (failConnections) {
            throw new SQLException("Communications link failure");
        }
        connectionThreads.add(Thread.currentThread().getName());
        openConnections.incrementAndGet();
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class},
                new ConnectionHandler());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return getConnection();
    }

    @Override
    public PrintWriter getLogWriter() {
        return null;
    }

    @Override
    public void setLogWriter(PrintWriter out) {
    }

    @Override
    public void setLoginTimeout(int seconds) {
    }

    @Override
    public int getLoginTimeout() {
        return 0;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        throw new SQLException("not a wrapper");
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return false;
    }

    @Override
    public void close() {
        closed.set(true);
    }

    // ------------------------------------------------------------------ state snapshot (transactions)

    private final class Snapshot {
        final Map<String, Map<String, Object>> p = new LinkedHashMap<>();
        final Map<String, TreeMap<Integer, String>> b = new HashMap<>();
        final Map<String, String> m = new HashMap<>(meta);
        final Map<String, String> d = new HashMap<>(discordSrv);
        final Map<String, TreeMap<String, String>> x = new HashMap<>();
        final Map<String, Map<String, Object>> lc = new LinkedHashMap<>();
        final Set<String> t = new LinkedHashSet<>(tables);

        Snapshot() {
            for (Map.Entry<String, TreeMap<String, String>> e : extra.entrySet()) {
                x.put(e.getKey(), new TreeMap<>(e.getValue()));
            }
            for (Map.Entry<String, Map<String, Object>> e : linkCodes.entrySet()) {
                lc.put(e.getKey(), new HashMap<>(e.getValue()));
            }
            for (Map.Entry<String, Map<String, Object>> e : players.entrySet()) {
                p.put(e.getKey(), new HashMap<>(e.getValue()));
            }
            for (Map.Entry<String, TreeMap<Integer, String>> e : backup.entrySet()) {
                b.put(e.getKey(), new TreeMap<>(e.getValue()));
            }
        }

        void restore() {
            players.clear();
            players.putAll(p);
            backup.clear();
            backup.putAll(b);
            meta.clear();
            meta.putAll(m);
            discordSrv.clear();
            discordSrv.putAll(d);
            extra.clear();
            extra.putAll(x);
            linkCodes.clear();
            linkCodes.putAll(lc);
            tables.clear();
            tables.addAll(t);
        }
    }

    // ------------------------------------------------------------------ Connection

    private final class ConnectionHandler implements InvocationHandler {
        private boolean autoCommit = true;
        private boolean open = true;
        private Snapshot txStart;

        @Override
        public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) throws Throwable {
            String name = method.getName();
            switch (name) {
                case "prepareStatement":
                    if (args.length != 1) {
                        throw new SQLException("unexpected prepareStatement overload");
                    }
                    ensureOpen();
                    return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PreparedStatement.class},
                            new StatementHandler((String) args[0]));
                case "createStatement":
                case "prepareCall":
                case "nativeSQL":
                    throw new SQLException("only prepared statements are allowed: " + name);
                case "setAutoCommit":
                    ensureOpen();
                    boolean value = (Boolean) args[0];
                    if (!autoCommit && value && txStart != null) {
                        txStart = null; // JDBC: switching autocommit on commits
                    }
                    if (autoCommit && !value) {
                        synchronized (FakeMySql.this) {
                            txStart = new Snapshot();
                        }
                    }
                    autoCommit = value;
                    return null;
                case "getAutoCommit":
                    return autoCommit;
                case "commit":
                    ensureOpen();
                    commits.incrementAndGet();
                    txStart = autoCommit ? null : new SnapshotLater().get();
                    return null;
                case "rollback":
                    ensureOpen();
                    rollbacks.incrementAndGet();
                    if (txStart != null) {
                        synchronized (FakeMySql.this) {
                            txStart.restore();
                            txStart = new Snapshot();
                        }
                    }
                    return null;
                case "close":
                    if (open) {
                        open = false;
                        if (!autoCommit && txStart != null) {
                            synchronized (FakeMySql.this) {
                                txStart.restore(); // closing with an open transaction rolls it back
                            }
                        }
                        openConnections.decrementAndGet();
                    }
                    return null;
                case "isClosed":
                    return !open;
                case "isValid":
                    return open;
                case "toString":
                    return "FakeMySqlConnection";
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                default:
                    throw new UnsupportedOperationException("FakeMySql: Connection." + name);
            }
        }

        private void ensureOpen() throws SQLException {
            if (!open) {
                throw new SQLException("connection closed");
            }
        }
    }

    /** Creates a fresh snapshot under the fake's lock (after a commit inside an open transaction). */
    private final class SnapshotLater {
        Snapshot get() {
            synchronized (FakeMySql.this) {
                return new Snapshot();
            }
        }
    }

    // ------------------------------------------------------------------ PreparedStatement

    private final class StatementHandler implements InvocationHandler {
        private final String sql;
        private final Map<Integer, Object> params = new HashMap<>();
        private int timeout;

        StatementHandler(String sql) {
            this.sql = sql;
        }

        @Override
        public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) throws Throwable {
            String name = method.getName();
            switch (name) {
                case "setString":
                case "setLong":
                case "setInt":
                    params.put((Integer) args[0], args[1]);
                    return null;
                case "setNull":
                    params.put((Integer) args[0], null);
                    return null;
                case "setQueryTimeout":
                    timeout = (Integer) args[0];
                    return null;
                case "executeQuery":
                    return resultSet(run(true));
                case "executeUpdate":
                    return run(false);
                case "close":
                case "clearParameters":
                    return null;
                case "toString":
                    return "FakeMySqlStatement[" + sql + "]";
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                default:
                    throw new UnsupportedOperationException("FakeMySql: PreparedStatement." + name);
            }
        }

        private String s(int i) {
            Object v = params.get(i);
            return v == null ? null : v.toString();
        }

        private long l(int i) {
            return ((Number) params.get(i)).longValue();
        }

        private int n(int i) {
            return ((Number) params.get(i)).intValue();
        }

        @SuppressWarnings("unchecked")
        private <T> T run(boolean query) throws SQLException {
            executed.add(sql);
            if (timeout <= 0) {
                withoutTimeout.add(sql);
            }
            synchronized (FakeMySql.this) {
                if (sql.equals(failSql)) {
                    if (failSkip-- <= 0) {
                        failSql = null;
                        throw new SQLException("injected failure on: " + sql);
                    }
                }
                Object result = query ? (Object) query() : (Object) update();
                return (T) result;
            }
        }

        private List<Map<String, Object>> query() throws SQLException {
            List<Map<String, Object>> out = new ArrayList<>();
            if (sql.equals(SqlStorage.SELECT_META)) {
                String v = meta.get(s(1));
                if (v != null) {
                    out.add(Collections.<String, Object>singletonMap("v", v));
                }
            } else if (sql.equals(SqlStorage.SELECT_PLAYER) || sql.equals(SqlStorage.SELECT_PLAYER_FOR_UPDATE)) {
                Map<String, Object> row = players.get(s(1));
                if (row != null) {
                    out.add(new HashMap<>(row));
                }
            } else if (sql.equals(SqlStorage.SELECT_BY_NAME)) {
                List<Map<String, Object>> m = filter("name_key", s(1));
                m.sort(Comparator.comparing((Map<String, Object> r) -> -((Number) r.get("updated")).longValue())
                        .thenComparing(r -> (String) r.get("uuid")));
                if (!m.isEmpty()) {
                    out.add(m.get(0));
                }
            } else if (sql.equals(SqlStorage.SELECT_BY_DISCORD)) {
                List<Map<String, Object>> m = filter("discord_id", s(1));
                m.sort(BY_NAME_KEY);
                out.addAll(m);
            } else if (sql.equals(SqlStorage.SELECT_LINKED_PAGE)) {
                List<Map<String, Object>> m = new ArrayList<>();
                for (Map<String, Object> r : players.values()) {
                    if (r.get("discord_id") != null) {
                        m.add(new HashMap<>(r));
                    }
                }
                m.sort(BY_NAME_KEY);
                int limit = n(1);
                int offset = n(2);
                for (int i = offset; i < m.size() && i < offset + limit; i++) {
                    out.add(m.get(i));
                }
            } else if (sql.equals(SqlStorage.COUNT_LINKED)) {
                int count = 0;
                for (Map<String, Object> r : players.values()) {
                    if (r.get("discord_id") != null) {
                        count++;
                    }
                }
                out.add(Collections.<String, Object>singletonMap("n", count));
            } else if (sql.equals(SqlStorage.SELECT_ANY)) {
                for (String id : players.keySet()) {
                    out.add(Collections.<String, Object>singletonMap("uuid", id));
                    break;
                }
            } else if (sql.equals(SqlStorage.SELECT_BACKUP)) {
                TreeMap<Integer, String> codes = backup.get(s(1));
                if (codes != null) {
                    for (String h : codes.values()) {
                        out.add(Collections.<String, Object>singletonMap("code_hash", h));
                    }
                }
            } else if (sql.equals(SqlStorage.SELECT_DISCORDSRV)) {
                String v = discordSrv.get(s(1));
                if (v != null) {
                    out.add(Collections.<String, Object>singletonMap("discord_id", v));
                }
            } else if (sql.equals(SqlStorage.SELECT_EXTRA)) {
                TreeMap<String, String> m = extra.get(s(1));
                if (m != null) {
                    for (Map.Entry<String, String> e : m.entrySet()) {
                        Map<String, Object> row = new HashMap<>();
                        row.put("k", e.getKey());
                        row.put("v", e.getValue());
                        out.add(row);
                    }
                }
            } else if (sql.equals(SqlStorage.SELECT_LINK_CODES)) {
                for (Map<String, Object> r : linkCodes.values()) {
                    out.add(new HashMap<>(r));
                }
            } else {
                throw new SQLException("FakeMySql does not understand query: " + sql);
            }
            return out;
        }

        private List<Map<String, Object>> filter(String column, String value) {
            List<Map<String, Object>> m = new ArrayList<>();
            for (Map<String, Object> r : players.values()) {
                if (value != null && value.equals(r.get(column))) {
                    m.add(new HashMap<>(r));
                }
            }
            return m;
        }

        private Integer update() throws SQLException {
            if (sql.equals(SqlStorage.CREATE_PLAYERS)) {
                tables.add(SqlStorage.PLAYERS);
                return 0;
            }
            if (sql.equals(SqlStorage.CREATE_BACKUP)) {
                tables.add(SqlStorage.BACKUP);
                return 0;
            }
            if (sql.equals(SqlStorage.CREATE_META)) {
                tables.add(SqlStorage.META);
                return 0;
            }
            if (sql.equals(SqlStorage.CREATE_DISCORDSRV)) {
                tables.add(SqlStorage.DISCORDSRV);
                return 0;
            }
            if (sql.equals(SqlStorage.INSERT_DISCORDSRV)) {
                if (discordSrv.containsKey(s(1))) {
                    throw new SQLException("Duplicate entry for key 'PRIMARY'", "23000", 1062);
                }
                discordSrv.put(s(1), s(2));
                return 1;
            }
            if (sql.equals(SqlStorage.DELETE_DISCORDSRV)) {
                return discordSrv.remove(s(1)) != null ? 1 : 0;
            }
            if (sql.equals(SqlStorage.CREATE_EXTRA)) {
                tables.add(SqlStorage.EXTRA);
                return 0;
            }
            if (sql.equals(SqlStorage.CREATE_LINK_CODES)) {
                tables.add(SqlStorage.LINK_CODES);
                return 0;
            }
            if (sql.equals(SqlStorage.INSERT_EXTRA)) {
                TreeMap<String, String> m = extra.computeIfAbsent(s(1), k -> new TreeMap<>());
                if (m.containsKey(s(2))) {
                    throw new SQLException("Duplicate entry for key 'PRIMARY'", "23000", 1062);
                }
                m.put(s(2), s(3));
                return 1;
            }
            if (sql.equals(SqlStorage.DELETE_EXTRA)) {
                TreeMap<String, String> m = extra.remove(s(1));
                return m == null ? 0 : m.size();
            }
            if (sql.equals(SqlStorage.INSERT_LINK_CODE)) {
                if (linkCodes.containsKey(s(1))) {
                    throw new SQLException("Duplicate entry for key 'PRIMARY'", "23000", 1062);
                }
                Map<String, Object> row = new HashMap<>();
                row.put("uuid", s(1));
                row.put("name", s(2));
                row.put("code_hash", s(3));
                row.put("expires", l(4));
                linkCodes.put(s(1), row);
                return 1;
            }
            if (sql.equals(SqlStorage.DELETE_LINK_CODE)) {
                return linkCodes.remove(s(1)) != null ? 1 : 0;
            }
            if (sql.equals(SqlStorage.INSERT_META_IF_ABSENT)) {
                if (meta.containsKey(s(1))) {
                    return 0;
                }
                meta.put(s(1), s(2));
                return 1;
            }
            if (sql.equals(SqlStorage.INSERT_PLAYER)) {
                String id = s(1);
                if (players.containsKey(id)) {
                    throw new SQLException("Duplicate entry '" + id + "' for key 'PRIMARY'", "23000", 1062);
                }
                Map<String, Object> row = new HashMap<>();
                row.put("uuid", id);
                row.put("name", s(2));
                row.put("name_key", s(3));
                row.put("discord_id", s(4));
                row.put("ip_hash", s(5));
                row.put("ip_trusted_until", l(6));
                row.put("failed_attempts", n(7));
                row.put("failed_since", l(8));
                row.put("updated", l(9));
                players.put(id, row);
                return 1;
            }
            if (sql.equals(SqlStorage.DELETE_PLAYER)) {
                return players.remove(s(1)) != null ? 1 : 0;
            }
            if (sql.equals(SqlStorage.INSERT_BACKUP)) {
                TreeMap<Integer, String> codes = backup.computeIfAbsent(s(1), k -> new TreeMap<>());
                if (codes.containsKey(n(2))) {
                    throw new SQLException("Duplicate entry for key 'PRIMARY'", "23000", 1062);
                }
                codes.put(n(2), s(3));
                return 1;
            }
            if (sql.equals(SqlStorage.DELETE_BACKUP)) {
                TreeMap<Integer, String> codes = backup.remove(s(1));
                return codes == null ? 0 : codes.size();
            }
            throw new SQLException("FakeMySql does not understand update: " + sql);
        }
    }

    private static final Comparator<Map<String, Object>> BY_NAME_KEY = Comparator
            .comparing((Map<String, Object> r) -> (String) r.get("name_key"))
            .thenComparing(r -> (String) r.get("uuid"));

    // ------------------------------------------------------------------ ResultSet

    private static ResultSet resultSet(List<Map<String, Object>> rows) {
        return (ResultSet) Proxy.newProxyInstance(FakeMySql.class.getClassLoader(), new Class<?>[]{ResultSet.class},
                new InvocationHandler() {
                    private int index = -1;

                    @Override
                    public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args)
                            throws Throwable {
                        String name = method.getName();
                        switch (name) {
                            case "next":
                                index++;
                                return index < rows.size();
                            case "getString": {
                                Object v = value(args[0]);
                                return v == null ? null : v.toString();
                            }
                            case "getLong": {
                                Object v = value(args[0]);
                                return v == null ? 0L : ((Number) v).longValue();
                            }
                            case "getInt": {
                                Object v = value(args[0]);
                                return v == null ? 0 : ((Number) v).intValue();
                            }
                            case "close":
                                return null;
                            case "toString":
                                return "FakeMySqlResultSet";
                            case "hashCode":
                                return System.identityHashCode(proxy);
                            case "equals":
                                return proxy == args[0];
                            default:
                                throw new UnsupportedOperationException("FakeMySql: ResultSet." + name);
                        }
                    }

                    private Object value(Object column) throws SQLException {
                        if (!(column instanceof String)) {
                            throw new SQLException("FakeMySql: read columns by label");
                        }
                        if (index < 0 || index >= rows.size()) {
                            throw new SQLException("no current row");
                        }
                        Map<String, Object> row = rows.get(index);
                        if (!row.containsKey(column)) {
                            throw new SQLException("Column '" + column + "' not found");
                        }
                        return row.get(column);
                    }
                });
    }
}

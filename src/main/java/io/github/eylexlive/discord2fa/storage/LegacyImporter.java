package io.github.eylexlive.discord2fa.storage;

import io.github.eylexlive.discord2fa.config.YamlFiles;
import io.github.eylexlive.discord2fa.core.DiscordIds;
import io.github.eylexlive.discord2fa.core.Java8;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import javax.sql.DataSource;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * One-time import of v3 data into v4 storage (spec 5.10). Package A owns the body.
 *
 * <p>Contract:
 * <ul>
 *   <li>Runs only when {@link Storage#canImportLegacy()} is true and v3 data exists: {@code database.yml} with
 *       {@code verify.<name>.discord: <discordId>} entries (v3 also wrote {@code .ip}, ignored, and
 *       {@code .backup-codes}, imported, see below), or (when {@code legacySql} is given) the v3 table {@code 2fa}
 *       ({@code player TEXT, discord VARCHAR(60), ip TEXT}) and {@code 2fa_backup} ({@code player, codes}) in that
 *       database. v3 stored the Discord id as text; trim it before validating. Read {@code database.yml} with
 *       {@code config.YamlFiles.load(File)} (UTF-8; never {@code loadConfiguration(File)}, which uses the platform
 *       charset on 1.8.8 and is rejected by the build).</li>
 *   <li>Each name is resolved with {@code nameToUuid}; entries whose Discord id fails
 *       {@code DiscordIds.isValidSnowflake} are skipped and counted. The Discord id is kept; IPs are NOT imported.
 *       v3 backup codes (A4 fix pass L4; v3 stored them in clear text as {@code "c1-c2-...-"}) are imported as
 *       salted SHA-256 hashes of the normalised code ({@code Hashing.hashBackupCode(serverSalt, normalize(code))},
 *       exactly how v4 stores its own), so a player keeps the codes they wrote down; a code is never logged.
 *       Records are written with {@link Storage#importLinks}, which never
 *       overwrites a link stored in the meantime (e.g. an admin {@code add} from the console while the import
 *       runs); {@code imported} counts what it reports as written.</li>
 *   <li>Integration chains it into the startup barrier ({@code init().thenCompose(v -> runIfNeeded())},
 *       {@code AuthService#setStartupBarrier}), so no player can join before it has finished.</li>
 *   <li>Afterwards {@code database.yml} is renamed to {@code database-v3-imported.yml}; old SQL tables are left
 *       untouched. A one-line summary is logged (counts only, no ids).</li>
 *   <li>Everything runs off the server thread. {@code nameToUuid} is called off the server thread too; the
 *       Integration package passes {@code name -> Bukkit.getOfflinePlayer(name).getUniqueId()} and documents that
 *       this may perform a Mojang lookup for names never seen on the server.</li>
 * </ul>
 */
public final class LegacyImporter {

    /** v3 YAML file name. */
    public static final String V3_FILE = "database.yml";
    /** Name the v3 file is renamed to after a successful import. */
    public static final String V3_FILE_IMPORTED = "database-v3-imported.yml";
    /**
     * FIX regressions-mig-unresolved-renamed: v3 entries whose name could not be resolved to a UUID (Mojang lookup
     * down, rate limit, unknown name) are kept here (player name and Discord id only, never IPs or backup codes) and
     * retried at every start until they resolve, even when the v4 storage is no longer empty.
     */
    public static final String V3_FILE_PENDING = "database-v3-pending.yml";

    static final String V3_TABLE = "2fa";
    /** Only the name and the Discord id; the v3 {@code ip} column is never read. */
    static final String SELECT_V3_LINKS = "SELECT player, discord FROM `2fa`";
    static final String V3_BACKUP_TABLE = "2fa_backup";
    /** v3 backup codes in clear text, {@code "c1-c2-...-"} per player (A4 fix pass L4). */
    static final String SELECT_V3_BACKUP = "SELECT player, codes FROM `2fa_backup`";
    static final int SQL_TIMEOUT_SECONDS = 30;
    static final int MAX_NAMES_LOGGED = 50;
    static final String SOURCE_YAML = "database.yml";
    static final String SOURCE_SQL = "mysql";
    static final String SOURCE_NONE = "none";
    static final String SOURCE_PENDING = "pending";

    /**
     * Summary of an import.
     *
     * @param ran      false if nothing was done (storage not empty or no v3 data)
     * @param source   {@code "database.yml"}, {@code "mysql"}, {@code "pending"}, combinations, or {@code "none"}
     * @param imported records written
     * @param skipped  entries skipped (invalid Discord id, unresolvable name)
     */
    public static final class Result {
        private final boolean ran;
        private final String source;
        private final int imported;
        private final int skipped;

        public Result(boolean ran, String source, int imported, int skipped) {
            this.ran = ran;
            this.source = source;
            this.imported = imported;
            this.skipped = skipped;
        }

        public boolean ran() {
            return ran;
        }

        public String source() {
            return source;
        }

        public int imported() {
            return imported;
        }

        public int skipped() {
            return skipped;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Result)) {
                return false;
            }
            Result that = (Result) o;
            return ran == that.ran
                    && Objects.equals(source, that.source)
                    && imported == that.imported
                    && skipped == that.skipped;
        }

        @Override
        public int hashCode() {
            return Objects.hash(ran, source, imported, skipped);
        }

        @Override
        public String toString() {
            return "Result[ran=" + ran + ", source=" + source + ", imported=" + imported + ", skipped=" + skipped + "]";
        }
    }

    private final Storage target;
    private final File dataFolder;
    private final DataSource legacySql;
    private final Function<String, UUID> nameToUuid;
    private final Logger logger;

    /**
     * @param target     v4 storage, already initialised
     * @param dataFolder plugin data folder (where {@code database.yml} lives)
     * @param legacySql  data source of the v3 MySQL database, or null to skip the SQL import
     * @param nameToUuid resolves a v3 player name to a UUID (may return null → skipped)
     * @param logger     plugin logger
     */
    public LegacyImporter(Storage target, File dataFolder, DataSource legacySql, Function<String, UUID> nameToUuid,
                          Logger logger) {
        this.target = Objects.requireNonNull(target, "target");
        this.dataFolder = Objects.requireNonNull(dataFolder, "dataFolder");
        this.legacySql = legacySql;
        this.nameToUuid = Objects.requireNonNull(nameToUuid, "nameToUuid");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    private volatile boolean cancelled;
    private volatile ExecutorService running;

    /**
     * Stops a running import (FIX threading-v3-import-outlives-disable): no further name look-ups, nothing written,
     * {@code database.yml} left in place (the import runs again at the next start). Called by {@code onDisable}
     * before the storage is closed. Idempotent, any thread.
     */
    public void cancel() {
        cancelled = true;
        ExecutorService exec = running;
        if (exec != null) {
            exec.shutdown(); // no interrupt: a resolver may be inside the server's own lookup code
        }
    }

    private void checkCancelled() {
        if (cancelled) {
            throw new StorageException("v3 import cancelled (plugin disabled); it runs again at the next start");
        }
    }

    /**
     * Imports if needed. Never completes exceptionally for "nothing to import"; I/O failures complete
     * exceptionally and leave {@code database.yml} in place.
     *
     * <p>Package A details:
     * <ul>
     *   <li>Everything after {@link Storage#canImportLegacy()} runs on a private daemon thread of this importer, never on
     *       the caller's or a storage thread (so {@code nameToUuid}, which may do a Mojang lookup, blocks neither the
     *       server nor the storage). The returned future completes only after {@link Storage#importLinks} is
     *       durable, so the startup barrier holds every join until the links are stored.</li>
     *   <li>Only an absent {@code database.yml} / absent table {@code 2fa} counts as "no v3 data". An unreadable or
     *       invalid {@code database.yml}, a {@code verify} value that is not a section, or a failing SQL read
     *       completes exceptionally (the barrier then fails closed), never as "nothing to import".</li>
     *   <li>An empty {@code database.yml} (v3 created it even when it used MySQL) is renamed and counts as no
     *       entries.</li>
     *   <li>Entries are de-duplicated by UUID (first wins; a second entry with another Discord id is logged as a
     *       conflict). {@code skipped} = entries read minus links written: invalid Discord id, blank or unresolvable
     *       name, duplicate, or a link already stored in v4.</li>
     *   <li>Rename: {@code database.yml} → {@code database-v3-imported.yml}; if that exists (an earlier import),
     *       {@code database-v3-imported-2.yml}, {@code -3}, ... (never overwritten). A failed rename after a durable
     *       import is a warning, not a failure: the links are stored and the storage is no longer empty, so the
     *       import does not run again.</li>
     *   <li>Pending entries from an earlier run are merged after the original sources. An invalid or unwritable
     *       retry file fails the migration so the operator can repair it without losing names.</li>
     *   <li>Logged: one summary line with counts; the names (not the Discord ids) of entries whose name could not
     *       be resolved, so an admin can link them again by hand.</li>
     * </ul>
     *
     * @return the summary
     */
    public CompletableFuture<Result> runIfNeeded() {
        ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Discord2FA-v3-import");
            t.setDaemon(true);
            return t;
        });
        running = exec;
        CompletableFuture<Result> result;
        try {
            result = target.canImportLegacy().thenComposeAsync(
                    eligible -> eligible ? importNow(exec) : pendingOnly(exec), exec);
        } catch (RuntimeException e) {
            result = Java8.failedFuture(new StorageException("v3 import could not start: " + e, e));
        }
        result.whenComplete((r, e) -> {
            exec.shutdown();
            running = null;
            if (e != null && cancelled) {
                logger.info("v3 data import stopped because the plugin was disabled; it runs again at the next start.");
            } else if (e != null) {
                logger.severe("v3 data import failed: "
                        + io.github.eylexlive.discord2fa.core.IpAddresses.redactAddresses(rootMessage(e))
                        + " (the import is retried on the next start)");
            }
        });
        return result;
    }

    /** Importer thread: storage holds data or has already imported v3 links. */
    private CompletableFuture<Result> pendingOnly(ExecutorService exec) {
        if (new File(dataFolder, V3_FILE).isFile()) {
            logger.info("Found v3 " + V3_FILE + " but the v4 store already has or has had player data; it is not imported"
                    + " again (rename or delete the file to silence this message).");
        }
        return retryPending(exec);
    }

    /** Importer thread: retries the entries of {@link #V3_FILE_PENDING}, if any. */
    private CompletableFuture<Result> retryPending(ExecutorService exec) {
        List<Entry> pending = readPending();
        if (pending.isEmpty()) {
            return CompletableFuture.completedFuture(new Result(false, SOURCE_NONE, 0, 0));
        }
        Map<UUID, PlayerRecord> records = new LinkedHashMap<>();
        List<Entry> still = new ArrayList<>();
        resolve(pending, records, still);
        if (records.isEmpty()) {
            logPending(still, true);
            return CompletableFuture.completedFuture(new Result(false, SOURCE_PENDING, 0, pending.size()));
        }
        CompletableFuture<Integer> written;
        try {
            written = target.importLinks(new ArrayList<>(records.values()));
        } catch (RuntimeException ex) {
            return Java8.failedFuture(new StorageException("v3 import could not write: " + ex, ex));
        }
        return written.thenApplyAsync(n -> {
            checkCancelled();
            writePending(still);
            logger.info("Imported " + n + " more v3 Discord link(s) from " + V3_FILE_PENDING + " (" + still.size()
                    + " still unresolved).");
            logPending(still, true);
            return new Result(true, SOURCE_PENDING, n, pending.size() - n);
        }, exec);
    }

    /** Importer thread. */
    private CompletableFuture<Result> importNow(ExecutorService exec) {
        File yamlFile = new File(dataFolder, V3_FILE);
        List<Entry> fromYaml = readYaml(yamlFile);
        List<Entry> fromSql = readSql();
        boolean yamlPresent = fromYaml != null;
        boolean sqlPresent = fromSql != null;
        if (!yamlPresent && !sqlPresent) {
            // every v3 entry was unresolved at an earlier start: only the pending ones remain
            return retryPending(exec);
        }
        List<Entry> entries = new ArrayList<>();
        if (yamlPresent) {
            entries.addAll(fromYaml);
        }
        if (sqlPresent) {
            entries.addAll(fromSql);
        }
        int yamlCount = yamlPresent ? fromYaml.size() : 0;
        int sqlCount = sqlPresent ? fromSql.size() : 0;
        String source = yamlCount > 0 && sqlCount > 0 ? SOURCE_YAML + "+" + SOURCE_SQL
                : yamlCount > 0 ? SOURCE_YAML : sqlCount > 0 ? SOURCE_SQL : SOURCE_NONE;

        // An earlier run may have resolved no names at all. The SQL tables remain, but the YAML
        // file may already have been archived. Keep its outstanding names when reading SQL again.
        List<Entry> pending = readPending();
        if (appendMissing(entries, pending)) {
            source = SOURCE_NONE.equals(source) ? SOURCE_PENDING : source + "+" + SOURCE_PENDING;
        }
        Map<UUID, PlayerRecord> records = new LinkedHashMap<>();
        List<Entry> unresolved = new ArrayList<>();
        int conflicts = resolve(entries, records, unresolved);
        final int total = entries.size();
        final int conflictCount = conflicts;
        final String finalSource = source;
        if (records.isEmpty()) {
            writePending(unresolved);
            return CompletableFuture.completedFuture(finish(yamlFile, yamlPresent, finalSource, total, 0,
                    unresolved, conflictCount));
        }
        // Once the target has any records, startup only checks the pending file. Save new
        // unresolved names first, retaining old ones until the corresponding links are durable.
        boolean hadPending = !pending.isEmpty();
        if (appendMissing(pending, unresolved)) {
            writePending(pending);
        }
        checkCancelled();
        CompletableFuture<Integer> written;
        try {
            written = target.importInitialLinks(new ArrayList<>(records.values()));
        } catch (RuntimeException ex) {
            return Java8.failedFuture(new StorageException("v3 import could not write: " + ex, ex));
        }
        return written.thenApplyAsync(n -> {
            if (hadPending) {
                writePending(unresolved);
            }
            return finish(yamlFile, yamlPresent, finalSource, total, n, unresolved, conflictCount);
        }, exec);
    }

    /** Preserve the original v3 entry (including backup codes) when a retry repeats it. */
    private static boolean appendMissing(List<Entry> entries, List<Entry> extra) {
        if (extra.isEmpty()) {
            return false;
        }
        Set<String> seen = new HashSet<>();
        for (Entry entry : entries) {
            if (entry.name != null && entry.discord != null) {
                seen.add(entry.name.trim() + "=" + entry.discord.trim());
            }
        }
        int before = entries.size();
        for (Entry entry : extra) {
            if (seen.add(entry.name + "=" + entry.discord)) {
                entries.add(entry);
            }
        }
        return entries.size() > before;
    }

    /**
     * Resolves names (importer thread). Valid entries go to {@code records} (first per UUID wins), entries whose name
     * resolves to nothing go to {@code unresolved}; invalid Discord ids and blank names are dropped.
     *
     * @return the number of conflicting duplicates
     */
    private int resolve(List<Entry> entries, Map<UUID, PlayerRecord> records, List<Entry> unresolved) {
        int conflicts = 0;
        withBackupCodes = 0;
        List<String> invalid = new ArrayList<>();
        for (Entry e : entries) {
            String discord = e.discord == null ? null : e.discord.trim();
            if (discord == null || !DiscordIds.isValidSnowflake(discord)) {
                if (e.name != null && !e.name.trim().isEmpty()) {
                    invalid.add(e.name.trim()); // FIX regressions-mig-invalid-ids-unnamed (the name, never the id)
                }
                continue;
            }
            String name = e.name == null ? "" : e.name.trim();
            if (name.isEmpty()) {
                continue;
            }
            checkCancelled();
            UUID uuid;
            try {
                uuid = nameToUuid.apply(name);
            } catch (RuntimeException ex) {
                logger.fine("v3 import: could not resolve " + name + ": " + ex);
                uuid = null;
            }
            checkCancelled();
            if (uuid == null) {
                unresolved.add(new Entry(name, discord)); // never the backup codes (pending file is plain text)
                continue;
            }
            PlayerRecord existing = records.get(uuid);
            if (existing != null) {
                if (!existing.discordId().equals(discord)) {
                    conflicts++;
                    logger.warning("v3 import: " + name + " and " + existing.lastName() + " resolve to the same"
                            + " player with different Discord accounts; the first entry (" + existing.lastName()
                            + ") is imported");
                }
                continue;
            }
            PlayerRecord record = PlayerRecord.linked(uuid, name, discord);
            List<String> hashes = backupHashes(e.backupCodes);
            if (!hashes.isEmpty()) {
                record = new PlayerRecord(uuid, name, discord, null, 0L, hashes, 0, 0L);
                withBackupCodes++;
            }
            records.put(uuid, record);
        }
        if (!invalid.isEmpty()) {
            int shown = Math.min(invalid.size(), MAX_NAMES_LOGGED);
            logger.warning("v3 import: " + invalid.size() + " v3 entr" + (invalid.size() == 1 ? "y has" : "ies have")
                    + " no valid Discord id and " + (invalid.size() == 1 ? "was" : "were") + " not imported: "
                    + String.join(", ", invalid.subList(0, shown)) + (invalid.size() > shown ? ", ..." : "")
                    + ". Add them by hand with /discord2fa addToVerifyList if they should be protected.");
        }
        return conflicts;
    }

    private Result finish(File yamlFile, boolean yamlPresent, String source, int total, int imported,
                          List<Entry> unresolved, int conflicts) {
        checkCancelled();
        if (yamlPresent) {
            renameImported(yamlFile);
        }
        int skipped = Math.max(0, total - imported);
        boolean ran = total > 0;
        if (ran) {
            logger.info("Imported " + imported + " v3 Discord link(s) from " + source + " (" + skipped + " of " + total
                    + " entries skipped: invalid Discord id, unknown player, duplicate or already linked). v3 IPs are not"
                    + " imported. v3 backup codes of " + withBackupCodes + " player(s) were imported (stored hashed);"
                    + " v3 made them with a weak random generator and code-lenght characters, so players should create"
                    + " new ones with /discord2fa generateBackupCodes.");
        } else if (yamlPresent) {
            logger.info("v3 " + V3_FILE + " held no links; renamed it.");
        }
        logPending(unresolved, false);
        if (conflicts > 0) {
            logger.warning("v3 import: " + conflicts + " conflicting duplicate entr" + (conflicts == 1 ? "y" : "ies")
                    + " skipped.");
        }
        return new Result(ran, source, imported, skipped);
    }

    private void logPending(List<Entry> unresolved, boolean retry) {
        if (unresolved.isEmpty()) {
            return;
        }
        int shown = Math.min(unresolved.size(), MAX_NAMES_LOGGED);
        List<String> names = new ArrayList<>(shown);
        for (int i = 0; i < shown; i++) {
            names.add(unresolved.get(i).name);
        }
        logger.warning("v3 import: " + unresolved.size() + " player name(s) could " + (retry ? "still " : "")
                + "not be resolved to a UUID and were not imported yet: " + String.join(", ", names)
                + (unresolved.size() > shown ? ", ..." : "") + ". The complete list is kept in " + V3_FILE_PENDING
                + " and retried at every start (or add them by hand with /discord2fa addToVerifyList).");
    }

    /** Writes the still-unresolved entries (name + Discord id only), or deletes the file when there are none. */
    private void writePending(List<Entry> unresolved) {
        checkCancelled();
        File f = new File(dataFolder, V3_FILE_PENDING);
        try {
            if (unresolved.isEmpty()) {
                Files.deleteIfExists(f.toPath());
                return;
            }
            YamlConfiguration yaml = new YamlConfiguration();
            List<String> lines = new ArrayList<>(unresolved.size());
            for (Entry e : unresolved) {
                lines.add(e.name + "=" + e.discord);
            }
            yaml.set("entries", lines);
            if (f.exists()) {
                YamlFiles.replaceTextKeepingAttributes(f.toPath().toRealPath().toFile(), yaml.saveToString());
            } else {
                YamlFiles.save(yaml, f);
            }
        } catch (IOException | RuntimeException e) {
            throw new StorageException("v3 import: could not update " + V3_FILE_PENDING
                    + " (" + e.getClass().getSimpleName() + "). Check the file and directory permissions.");
        }
    }

    /** A malformed retry list must never be interpreted as an empty list and silently discarded. */
    private List<Entry> readPending() {
        File f = new File(dataFolder, V3_FILE_PENDING);
        List<Entry> out = new ArrayList<>();
        if (Files.notExists(f.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            return out;
        }
        YamlConfiguration yaml;
        try {
            yaml = YamlFiles.load(f);
        } catch (IOException | InvalidConfigurationException | RuntimeException e) {
            throw new StorageException("v3 import: " + V3_FILE_PENDING + " could not be read"
                    + YamlFiles.errorPosition(e) + ". Fix or restore the file.");
        }
        List<?> lines = yaml.getList("entries");
        if (lines == null) {
            throw new StorageException("v3 import: expected an entries list in " + V3_FILE_PENDING);
        }
        for (Object raw : lines) {
            String line = raw instanceof String ? (String) raw : "";
            int eq = line.lastIndexOf('=');
            if (eq <= 0 || line.substring(0, eq).trim().isEmpty()
                    || !DiscordIds.isValidSnowflake(line.substring(eq + 1).trim())) {
                throw new StorageException("v3 import: invalid entry " + (out.size() + 1) + " in "
                        + V3_FILE_PENDING + ". Expected player=DiscordID.");
            }
            out.add(new Entry(line.substring(0, eq).trim(), line.substring(eq + 1).trim()));
        }
        return out;
    }

    private void renameImported(File yamlFile) {
        if (!yamlFile.exists()) {
            return;
        }
        File dest = new File(dataFolder, V3_FILE_IMPORTED);
        for (int i = 2; dest.exists() && i < 1000; i++) {
            dest = new File(dataFolder, V3_FILE_IMPORTED.replace(".yml", "-" + i + ".yml"));
        }
        try {
            Files.move(yamlFile.toPath(), dest.toPath());
        } catch (IOException | RuntimeException e) {
            logger.warning("v3 import: the links are stored, but " + V3_FILE + " could not be renamed to "
                    + dest.getName() + " (" + e + "); rename or delete it by hand.");
        }
    }

    /** @return entries, or null if the file does not exist; throws {@link StorageException} if unreadable */
    private List<Entry> readYaml(File f) {
        if (Files.notExists(f.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        String text;
        YamlConfiguration yaml;
        try {
            text = YamlFiles.readText(f);
            yaml = YamlFiles.parse(text);
        } catch (IOException e) {
            throw new StorageException("could not read v3 " + V3_FILE + " (" + e + ")", e);
        } catch (InvalidConfigurationException | RuntimeException e) {
            // never the parser message: it can quote the file's clear-text IPs and plain backup codes (I)
            throw new StorageException("v3 " + V3_FILE + " is not valid YAML" + YamlFiles.errorPosition(e)
                    + "; fix or move it away");
        }
        List<Entry> out = new ArrayList<>();
        if (!yaml.contains("verify")) {
            return out;
        }
        ConfigurationSection verify = yaml.getConfigurationSection("verify");
        if (verify == null) {
            throw new StorageException("v3 " + V3_FILE + ": 'verify' is not a section; fix or move the file away");
        }
        for (String name : verify.getKeys(false)) {
            ConfigurationSection p = verify.getConfigurationSection(name);
            // v3 wrote verify.<name>.discord, .ip (ignored) and .backup-codes ("c1-c2-...-", imported hashed)
            out.add(new Entry(name, p == null ? null : p.getString("discord"),
                    p == null ? null : p.getString("backup-codes")));
        }
        return out;
    }

    /** @return entries, or null if no legacy data source or no table {@code 2fa}; throws on SQL failure */
    private List<Entry> readSql() {
        if (legacySql == null) {
            return null;
        }
        try (Connection c = legacySql.getConnection()) {
            if (!tableExists(c, V3_TABLE)) {
                return null;
            }
            Map<String, String> codes = new java.util.HashMap<>();
            try {
                if (tableExists(c, V3_BACKUP_TABLE)) {
                    try (PreparedStatement ps = c.prepareStatement(SELECT_V3_BACKUP)) {
                        ps.setQueryTimeout(SQL_TIMEOUT_SECONDS);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs != null && rs.next()) {
                                if (rs.getString(1) != null) {
                                    codes.put(rs.getString(1), rs.getString(2));
                                }
                            }
                        }
                    }
                }
            } catch (SQLException e) {
                // the links matter more than the codes: import the links, players make new backup codes
                codes.clear();
                logger.warning("v3 import: the v3 backup codes (table " + V3_BACKUP_TABLE + ") could not be read"
                        + " (SQLState " + e.getSQLState() + "); the links are imported without them.");
            }
            List<Entry> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(SELECT_V3_LINKS)) {
                ps.setQueryTimeout(SQL_TIMEOUT_SECONDS);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String name = rs.getString(1);
                        out.add(new Entry(name, rs.getString(2), name == null ? null : codes.get(name)));
                    }
                }
            }
            return out;
        } catch (SQLException e) {
            throw new StorageException("could not read the v3 MySQL table " + V3_TABLE + " ("
                    + io.github.eylexlive.discord2fa.core.IpAddresses.redactAddresses(e.getMessage())
                    + ", SQLState " + e.getSQLState() + ")", e);
        }
    }

    private static boolean tableExists(Connection c, String table) throws SQLException {
        DatabaseMetaData md = c.getMetaData();
        try (ResultSet rs = md.getTables(c.getCatalog(), null, table, new String[]{"TABLE"})) {
            while (rs != null && rs.next()) {
                if (table.equalsIgnoreCase(rs.getString("TABLE_NAME"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String rootMessage(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null && c.getCause() != c) {
            c = c.getCause();
        }
        return c.getMessage() != null ? c.getMessage() : c.toString();
    }

    /**
     * Guards a name resolver for online-mode servers (contract request to Integration, docs/v4-notes/A.md):
     * {@code Bukkit.getOfflinePlayer(name)} never returns null; when its Mojang lookup fails it silently returns the
     * name-derived offline UUID ({@code UUID.nameUUIDFromBytes("OfflinePlayer:" + name)}), which would store the
     * link under a UUID the real (online-mode) player never has, leaving them unchallenged. With
     * {@code onlineMode} true, that exact UUID is mapped to null (entry skipped and its name logged). On an
     * offline-mode server the name-derived UUID is the real one and is passed through.
     *
     * @param resolver   the underlying resolver (may return null)
     * @param onlineMode the server's {@code getOnlineMode()} (behind a proxy, the proxy's mode)
     * @return the guarded resolver
     */
    public static Function<String, UUID> rejectingOfflineUuids(Function<String, UUID> resolver, boolean onlineMode) {
        Objects.requireNonNull(resolver, "resolver");
        return name -> {
            UUID uuid = resolver.apply(name);
            if (uuid != null && onlineMode && uuid.equals(offlineUuid(name))) {
                return null;
            }
            return uuid;
        };
    }

    /**
     * @param name player name
     * @return the UUID an offline-mode server derives from the name
     */
    static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    /** Players whose v3 backup codes were imported by the last {@link #resolve} (importer thread only). */
    private int withBackupCodes;

    /**
     * Hashes v3 backup codes the way v4 stores its own: salted SHA-256 of the normalised code (the unsalted form when
     * the salt is not available; {@code AuthSession#submitCode} accepts both). Codes that are not plain letters and
     * digits (e.g. v3's "Invalid code type..." text for a wrong code-type) are dropped. Never logs a code.
     *
     * @param raw v3 value {@code "c1-c2-...-"}, may be null
     * @return the hashes, possibly empty
     */
    List<String> backupHashes(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) {
            return out;
        }
        String salt;
        try {
            salt = target.serverSalt();
        } catch (RuntimeException e) {
            salt = null;
        }
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (String part : raw.split("-")) {
            String code = io.github.eylexlive.discord2fa.core.CodeGenerator.normalize(part);
            if (code.isEmpty() || code.length() > 32 || !code.matches("[A-Z0-9]+")) {
                continue;
            }
            if (seen.add(code)) {
                out.add(io.github.eylexlive.discord2fa.core.Hashing.hashBackupCode(salt, code));
            }
        }
        return out;
    }

    private static final class Entry {
        final String name;
        final String discord;
        final String backupCodes;

        Entry(String name, String discord) {
            this(name, discord, null);
        }

        Entry(String name, String discord, String backupCodes) {
            this.name = name;
            this.discord = discord;
            this.backupCodes = backupCodes;
        }
    }
}

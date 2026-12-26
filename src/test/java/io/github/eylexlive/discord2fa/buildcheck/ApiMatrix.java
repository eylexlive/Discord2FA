package io.github.eylexlive.discord2fa.buildcheck;

import io.github.eylexlive.discord2fa.compat.ApiElement;
import io.github.eylexlive.discord2fa.compat.Capability;
import io.github.eylexlive.discord2fa.compat.ReflectiveApi;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The per-version API matrix (spec A1.4, package P). Rows: every server API element the plugin references
 * directly (extracted from the constant pools and descriptors of the shaded jar, so bundled libraries such as
 * bStats are included), every element it reaches by reflection ({@link ReflectiveApi}, the same objects the
 * runtime code uses) and the derived {@link Capability} set. Columns: the real {@code spigot-api} (+ matching
 * {@code bungeecord-chat}) jar of each matrix version, resolved by Maven into {@code target/api-matrix/<label>}.
 * Resolution follows JVM linking: owner class, then superclasses, then superinterfaces; name and full
 * descriptor (return type included) must match; Methodref vs InterfaceMethodref must match the owner's kind.
 */
final class ApiMatrix {

    static final String PLUGIN_BASE = "io/github/eylexlive/discord2fa/";
    static final String PRESENT = "present";
    static final String HANDLED = "absent-handled";
    static final String UNHANDLED = "absent-UNHANDLED";

    /** One matrix version. */
    static final class Version {
        final String label;
        final File dir;
        final File spigotJar;
        final File chatJar;
        final File snakeyamlJar;
        final File guavaJar;
        /** Every jar of this version: spigot-api, its bungeecord artifacts, snakeyaml, guava. */
        final List<File> allJars;
        final ClassPool pool;

        Version(String label, File dir, ClassPool jdk) {
            this.label = label;
            this.dir = dir;
            this.spigotJar = find(dir, "spigot-api-");
            this.chatJar = find(dir, "bungeecord-chat-");
            this.snakeyamlJar = find(dir, "snakeyaml-");
            this.guavaJar = find(dir, "guava-");
            File[] jars = dir.listFiles(f -> f.getName().endsWith(".jar"));
            List<File> list = new ArrayList<>(Arrays.asList(jars == null ? new File[0] : jars));
            list.sort(Comparator.comparing(File::getName));
            this.allJars = Collections.unmodifiableList(list);
            this.pool = ClassPool.chain(ClassPool.of(allJars), jdk);
        }

        String describe() {
            StringBuilder others = new StringBuilder();
            for (File f : allJars) {
                if (!f.equals(spigotJar)) {
                    others.append(others.length() == 0 ? "" : ", ").append('`').append(f.getName()).append('`');
                }
            }
            return "`" + spigotJar.getName() + "` (sha256 " + sha256(spigotJar).substring(0, 12) + ", newest entry "
                    + newestEntry(spigotJar) + ") + " + others;
        }
    }

    /** One table row. */
    static final class Row {
        final String element;
        final String usedBy;
        final String howAbsent;
        final Map<String, String> cells = new LinkedHashMap<>();

        Row(String element, String usedBy, String howAbsent) {
            this.element = element;
            this.usedBy = usedBy;
            this.howAbsent = howAbsent;
        }

        boolean unhandled() {
            for (String c : cells.values()) {
                if (c.startsWith(UNHANDLED)) {
                    return true;
                }
            }
            return false;
        }
    }

    final List<Version> versions;
    final List<Row> capabilityRows = new ArrayList<>();
    final List<Row> reflectiveRows = new ArrayList<>();
    final List<Row> directRows = new ArrayList<>();
    final List<Row> supertypeRows = new ArrayList<>();
    final List<Row> bundledRows = new ArrayList<>();
    final List<Row> hookRows = new ArrayList<>();
    final List<String> hookJars = new ArrayList<>();

    ApiMatrix(List<Version> versions) {
        this.versions = versions;
    }

    // ------------------------------------------------------------------ namespaces

    static boolean isServerNamespace(String c) {
        return c.startsWith("org/bukkit/") || c.startsWith("org/spigotmc/") || c.startsWith("net/md_5/")
                || c.startsWith("com/destroystokyo/") || c.startsWith("io/papermc/") || c.startsWith("net/kyori/")
                || c.startsWith("co/aikar/");
    }

    /** Libraries the server bundles in different versions (guava 17 to 33, snakeyaml 1.15 to 2.x, ...). */
    static boolean isBundledLibrary(String c) {
        return c.startsWith("com/google/common/") || c.startsWith("com/google/gson/")
                || c.startsWith("org/yaml/snakeyaml/") || c.startsWith("org/apache/commons/lang/")
                || c.startsWith("org/apache/commons/lang3/") || c.startsWith("org/json/simple/")
                || c.startsWith("com/avaje/") || c.startsWith("javax/persistence/") || c.startsWith("org/joml/")
                || c.startsWith("it/unimi/dsi/fastutil/") || c.startsWith("org/apache/logging/log4j/");
    }

    static boolean isHookNamespace(String c) {
        return c.startsWith("fr/xephi/authme/") || c.startsWith("github/scarsz/discordsrv/")
                || c.startsWith("org/geysermc/floodgate/"); // Floodgate API (hardening, spec A3.5)
    }

    // ------------------------------------------------------------------ loading

    static List<Version> loadVersions(File matrixDir, ClassPool jdk) {
        File[] dirs = matrixDir.listFiles(f -> f.isDirectory() && !f.getName().equals("hooks"));
        if (dirs == null || dirs.length == 0) {
            throw new IllegalStateException("no matrix jars in " + matrixDir + " (maven-dependency-plugin copy)");
        }
        List<File> sorted = new ArrayList<>(Arrays.asList(dirs));
        sorted.sort(Comparator.comparing(File::getName, ApiMatrix::compareVersions));
        List<Version> out = new ArrayList<>();
        for (File d : sorted) {
            out.add(new Version(d.getName(), d, jdk));
        }
        return out;
    }

    static int compareVersions(String a, String b) {
        String[] x = a.split("[.\\-]");
        String[] y = b.split("[.\\-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            String p = i < x.length ? x[i] : "0";
            String q = i < y.length ? y[i] : "0";
            int c;
            if (p.matches("\\d+") && q.matches("\\d+")) {
                c = Long.compare(Long.parseLong(p), Long.parseLong(q));
            } else {
                c = p.compareTo(q);
            }
            if (c != 0) {
                return c;
            }
        }
        return 0;
    }

    static File find(File dir, String prefix) {
        File[] files = dir.listFiles(f -> f.getName().startsWith(prefix) && f.getName().endsWith(".jar"));
        if (files == null || files.length != 1) {
            throw new IllegalStateException("expected exactly one " + prefix + "*.jar in " + dir + ", found "
                    + (files == null ? 0 : files.length));
        }
        return files[0];
    }

    // ------------------------------------------------------------------ rows

    /** Capability rows: present when all elements are present in that version. */
    void buildCapabilityRows() {
        for (Capability c : Capability.values()) {
            List<String> parts = new ArrayList<>();
            for (ApiElement e : c.requires()) {
                parts.add(e.describe());
            }
            Row row = new Row(c.name(), String.join("<br>", parts), "see the elements below");
            for (Version v : versions) {
                boolean all = true;
                for (ApiElement e : c.requires()) {
                    all &= reflectivePresent(e, v.pool);
                }
                row.cells.put(v.label, all ? PRESENT : HANDLED);
            }
            capabilityRows.add(row);
        }
    }

    void buildReflectiveRows() {
        for (ApiElement e : ReflectiveApi.all()) {
            Row row = new Row(e.describe(), "compat (reflection)",
                    e.whenAbsent() == null ? "required" : e.whenAbsent());
            for (Version v : versions) {
                boolean present = reflectivePresent(e, v.pool);
                row.cells.put(v.label, present ? PRESENT : e.whenAbsent() == null ? UNHANDLED : HANDLED);
            }
            reflectiveRows.add(row);
        }
    }

    static boolean reflectivePresent(ApiElement e, ClassPool pool) {
        ClassFile owner = pool.get(e.owner());
        if (owner == null) {
            return false;
        }
        switch (e.kind()) {
            case CLASS:
                return true;
            case SUPERTYPE:
                return pool.isSubtype(e.owner(), e.name());
            case CONSTRUCTOR:
                return ClassPool.declared(owner, false, "<init>", e.descriptor()) != null;
            case STATIC_FIELD: {
                ClassFile.Member m = pool.findMemberInfo(owner, true, e.name(), e.descriptor());
                return m != null && m.isStatic();
            }
            case STATIC_METHOD: {
                ClassFile.Member m = pool.findMemberInfo(owner, false, e.name(), e.descriptor());
                return m != null && m.isStatic();
            }
            case METHOD: {
                ClassFile.Member m = pool.findMemberInfo(owner, false, e.name(), e.descriptor());
                return m != null && !m.isStatic();
            }
            default:
                return false;
        }
    }

    /**
     * Direct references of every class in {@code jar}: server classes (constant pool, descriptors, supertypes),
     * server members (incl. members inherited by the plugin's own classes from server supertypes), server-bundled
     * libraries and hook-plugin references.
     */
    void buildDirectRows(ClassPool jar, ClassPool hooks) {
        Map<String, Set<String>> classes = new TreeMap<>();
        Map<String, Set<String>> bundled = new TreeMap<>();
        Map<String, Set<String>> hookClasses = new TreeMap<>();
        Map<String, Object[]> members = new TreeMap<>();
        Map<String, Set<String>> memberUsers = new TreeMap<>();
        Map<String, Object[]> hookMembers = new TreeMap<>();
        Map<String, Set<String>> hookMemberUsers = new TreeMap<>();

        for (ClassFile cf : jar.own().values()) {
            String user = ShadedJarCheck.abbreviate(cf.name);
            Set<String> mentioned = new TreeSet<>(cf.classRefs);
            mentioned.addAll(cf.descriptorClassRefs);
            if (cf.superName != null) {
                mentioned.add(cf.superName);
            }
            mentioned.addAll(cf.interfaces);
            for (String c : mentioned) {
                if (isServerNamespace(c)) {
                    classes.computeIfAbsent(c, k -> new TreeSet<>()).add(user);
                } else if (isBundledLibrary(c)) {
                    bundled.computeIfAbsent(c, k -> new TreeSet<>()).add(user);
                } else if (isHookNamespace(c)) {
                    hookClasses.computeIfAbsent(c, k -> new TreeSet<>()).add(user);
                }
            }
            for (ClassFile.MemberRef r : cf.memberRefs) {
                if (r.owner.startsWith("[")) {
                    continue;
                }
                if (isServerNamespace(r.owner)) {
                    String key = r.toString();
                    members.put(key, new Object[]{r, null});
                    memberUsers.computeIfAbsent(key, k -> new TreeSet<>()).add(user);
                } else if (isHookNamespace(r.owner)) {
                    String key = r.toString();
                    hookMembers.put(key, new Object[]{r, null});
                    hookMemberUsers.computeIfAbsent(key, k -> new TreeSet<>()).add(user);
                } else if (jar.has(r.owner) && !"<init>".equals(r.name)) {
                    // a member reached through one of our own classes but declared by a server supertype
                    ClassFile own = jar.get(r.owner);
                    if (jar.findMember(own, r.kind == ClassFile.RefKind.FIELD, r.name, r.descriptor) != null) {
                        continue;
                    }
                    List<String> serverSupers = serverSupertypes(jar, own);
                    if (serverSupers.isEmpty()) {
                        continue;
                    }
                    String key = (r.kind == ClassFile.RefKind.FIELD
                            ? serverSupers.get(0) + "." + r.name + " : " + r.descriptor
                            : serverSupers.get(0) + "#" + r.name + r.descriptor)
                            + " (inherited by " + ShadedJarCheck.abbreviate(r.owner) + ")";
                    members.put(key, new Object[]{r, serverSupers});
                    memberUsers.computeIfAbsent(key, k -> new TreeSet<>()).add(user);
                }
            }
        }

        for (Map.Entry<String, Set<String>> e : classes.entrySet()) {
            Row row = new Row("class " + e.getKey().replace('/', '.'), users(e.getValue()), "-");
            for (Version v : versions) {
                row.cells.put(v.label, v.pool.has(e.getKey()) ? PRESENT : UNHANDLED);
            }
            directRows.add(row);
        }
        for (Map.Entry<String, Object[]> e : members.entrySet()) {
            ClassFile.MemberRef r = (ClassFile.MemberRef) e.getValue()[0];
            @SuppressWarnings("unchecked")
            List<String> viaSupers = (List<String>) e.getValue()[1];
            Row row = new Row(e.getKey().replace('/', '.'), users(memberUsers.get(e.getKey())), "-");
            for (Version v : versions) {
                row.cells.put(v.label, viaSupers == null ? cell(v.pool.resolve(r)) : inherited(v.pool, r, viaSupers));
            }
            directRows.add(row);
        }
        for (Map.Entry<String, Set<String>> e : bundled.entrySet()) {
            Row row = new Row("class " + e.getKey().replace('/', '.'), users(e.getValue()),
                    "never: the server bundles a different version on each release; shade and relocate it");
            for (Version v : versions) {
                row.cells.put(v.label, UNHANDLED + " (server-bundled library)");
            }
            bundledRows.add(row);
        }
        for (Map.Entry<String, Set<String>> e : hookClasses.entrySet()) {
            Row row = new Row("class " + e.getKey().replace('/', '.'), users(e.getValue()), "-");
            row.cells.put("hook jar", hooks.has(e.getKey()) ? PRESENT : UNHANDLED);
            hookRows.add(row);
        }
        for (Map.Entry<String, Object[]> e : hookMembers.entrySet()) {
            ClassFile.MemberRef r = (ClassFile.MemberRef) e.getValue()[0];
            Row row = new Row(e.getKey().replace('/', '.'), users(hookMemberUsers.get(e.getKey())), "-");
            row.cells.put("hook jar", cell(hooks.resolve(r)));
            hookRows.add(row);
        }
    }

    /**
     * Supertype linkage rows (one per class in {@code jar} that extends or implements server API, directly or
     * through its own superclasses): presence alone is not enough. Per version, a server superclass must be a
     * non-final class, every directly implemented server interface must be an interface, and no method the class
     * declares may override a {@code final} method of its server superclass chain; otherwise the class fails to
     * load ({@code IncompatibleClassChangeError} / {@code VerifyError}) on that version.
     */
    void buildSupertypeRows(ClassPool jar) {
        List<ClassFile> sorted = new ArrayList<>(jar.own().values());
        sorted.sort(Comparator.comparing(c -> c.name));
        for (ClassFile cf : sorted) {
            List<String> parts = new ArrayList<>();
            if (cf.superName != null && isServerNamespace(cf.superName)) {
                parts.add("extends " + cf.superName.replace('/', '.'));
            } else {
                String sc = serverSuperclass(jar, cf);
                if (sc != null) {
                    parts.add("extends (via own classes) " + sc.replace('/', '.'));
                }
            }
            for (String i : cf.interfaces) {
                if (isServerNamespace(i)) {
                    parts.add("implements " + i.replace('/', '.'));
                }
            }
            if (parts.isEmpty()) {
                continue;
            }
            String user = ShadedJarCheck.abbreviate(cf.name);
            Row row = new Row(cf.name.substring(cf.name.lastIndexOf('/') + 1) + ": " + String.join(", ", parts),
                    user, "-");
            for (Version v : versions) {
                row.cells.put(v.label, supertypeCell(v.pool, jar, cf));
            }
            supertypeRows.add(row);
        }
    }

    /** @return the first server class in {@code cf}'s superclass chain, walking through classes of {@code jar} */
    static String serverSuperclass(ClassPool jar, ClassFile cf) {
        Set<String> seen = new TreeSet<>();
        String s = cf.superName;
        while (s != null && seen.add(s)) {
            if (isServerNamespace(s)) {
                return s;
            }
            ClassFile own = jar.own().get(s);
            if (own == null) {
                return null;
            }
            s = own.superName;
        }
        return null;
    }

    /**
     * @param pool one version's pool (server jars chained with the JDK)
     * @param jar  the scanned classes (for intermediate superclasses)
     * @param cf   one scanned class
     * @return {@link #PRESENT} or {@link #UNHANDLED} with the reasons
     */
    static String supertypeCell(ClassPool pool, ClassPool jar, ClassFile cf) {
        List<String> problems = new ArrayList<>();
        if (cf.superName != null && isServerNamespace(cf.superName)) {
            ClassFile s = pool.get(cf.superName);
            if (s == null) {
                problems.add("superclass missing");
            } else {
                if (s.isInterface()) {
                    problems.add("superclass is an interface");
                }
                if (s.isFinal()) {
                    problems.add("superclass is final");
                }
            }
        }
        for (String i : cf.interfaces) {
            if (!isServerNamespace(i)) {
                continue;
            }
            ClassFile ic = pool.get(i);
            if (ic == null) {
                problems.add(i.substring(i.lastIndexOf('/') + 1) + " missing");
            } else if (!ic.isInterface()) {
                problems.add(i.substring(i.lastIndexOf('/') + 1) + " is a class, not an interface");
            }
        }
        String sc = serverSuperclass(jar, cf);
        if (sc != null) {
            for (ClassFile.Member m : cf.methods) {
                if (m.isStatic() || m.isPrivate() || m.name.startsWith("<")) {
                    continue;
                }
                Set<String> seen = new TreeSet<>();
                for (ClassFile c = pool.get(sc); c != null && seen.add(c.name);
                     c = c.superName == null ? null : pool.get(c.superName)) {
                    ClassFile.Member d = ClassPool.declared(c, false, m.name, m.descriptor);
                    if (d == null || d.isPrivate() || d.isStatic()) {
                        continue;
                    }
                    if (d.isFinal()) {
                        problems.add("overrides final " + c.name.substring(c.name.lastIndexOf('/') + 1) + "#"
                                + m.name + m.descriptor);
                    }
                    break;
                }
            }
        }
        return problems.isEmpty() ? PRESENT : UNHANDLED + " (" + String.join("; ", problems) + ")";
    }

    private static List<String> serverSupertypes(ClassPool jar, ClassFile own) {
        List<String> out = new ArrayList<>();
        List<ClassFile> queue = new ArrayList<>();
        queue.add(own);
        Set<String> seen = new TreeSet<>();
        while (!queue.isEmpty()) {
            ClassFile c = queue.remove(0);
            List<String> sups = new ArrayList<>();
            if (c.superName != null) {
                sups.add(c.superName);
            }
            sups.addAll(c.interfaces);
            for (String s : sups) {
                if (!seen.add(s)) {
                    continue;
                }
                if (isServerNamespace(s)) {
                    out.add(s);
                } else if (jar.has(s)) {
                    queue.add(jar.get(s));
                }
            }
        }
        return out;
    }

    private static String inherited(ClassPool pool, ClassFile.MemberRef r, List<String> supers) {
        for (String s : supers) {
            ClassFile c = pool.get(s);
            if (c != null && pool.findMember(c, r.kind == ClassFile.RefKind.FIELD, r.name, r.descriptor) != null) {
                return PRESENT;
            }
        }
        return UNHANDLED;
    }

    private static String cell(ClassPool.Resolution r) {
        switch (r) {
            case FOUND:
                return PRESENT;
            case KIND_MISMATCH:
                return UNHANDLED + " (class/interface kind changed)";
            case CLASS_MISSING:
                return UNHANDLED + " (class missing)";
            default:
                return UNHANDLED;
        }
    }

    private static String users(Set<String> users) {
        if (users == null) {
            return "";
        }
        List<String> list = new ArrayList<>(users);
        if (list.size() > 4) {
            return String.join(", ", list.subList(0, 4)) + " +" + (list.size() - 4);
        }
        return String.join(", ", list);
    }

    List<Row> allRows() {
        List<Row> all = new ArrayList<>(capabilityRows);
        all.addAll(reflectiveRows);
        all.addAll(directRows);
        all.addAll(supertypeRows);
        all.addAll(bundledRows);
        all.addAll(hookRows);
        return all;
    }

    List<String> unhandled() {
        List<String> out = new ArrayList<>();
        for (Row r : allRows()) {
            if (r.unhandled()) {
                out.add(r.element + " " + r.cells);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ pins

    /**
     * @return drift messages: a pinned bungeecord-chat / snakeyaml / guava version that differs from what that
     * version's own spigot-api pom declares
     */
    List<String> checkPins() {
        List<String> out = new ArrayList<>();
        for (Version v : versions) {
            String pom = embeddedPom(v.spigotJar);
            String chat = declared(pom, "bungeecord-chat");
            if (chat == null) {
                chat = declared(pom, "bungeecord-serializer");
            }
            compare(out, v, "bungeecord-chat", chat, baseVersion(v.chatJar.getName(), "bungeecord-chat-"));
            for (File f : v.allJars) {
                for (String extra : new String[]{"bungeecord-serializer-", "bungeecord-dialog-"}) {
                    if (f.getName().startsWith(extra)) {
                        compare(out, v, extra.substring(0, extra.length() - 1), chat, baseVersion(f.getName(), extra));
                    }
                }
            }
            compare(out, v, "snakeyaml", declared(pom, "snakeyaml"), baseVersion(v.snakeyamlJar.getName(), "snakeyaml-"));
            compare(out, v, "guava", declared(pom, "guava"), baseVersion(v.guavaJar.getName(), "guava-"));
        }
        return out;
    }

    private static void compare(List<String> out, Version v, String what, String declared, String used) {
        if (declared == null || !declared.equals(used)) {
            out.add(v.label + ": " + what + " pinned " + used + " but spigot-api pom declares " + declared);
        }
    }

    static String baseVersion(String fileName, String prefix) {
        String v = fileName.substring(prefix.length(), fileName.length() - ".jar".length());
        return v.replaceAll("-\\d{8}\\.\\d{6}-\\d+$", "-SNAPSHOT");
    }

    static String declared(String pom, String artifactId) {
        Matcher m = Pattern.compile("<artifactId>" + Pattern.quote(artifactId) + "</artifactId>\\s*<version>([^<]+)</version>")
                .matcher(pom);
        return m.find() ? m.group(1).trim() : null;
    }

    static String embeddedPom(File jar) {
        try (ZipFile zip = new ZipFile(jar)) {
            for (ZipEntry e : Collections.list(zip.entries())) {
                if (e.getName().startsWith("META-INF/maven/") && e.getName().endsWith("/pom.xml")) {
                    return new String(ClassPool.read(zip, e), StandardCharsets.UTF_8);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        throw new IllegalStateException("no embedded pom in " + jar);
    }

    static String sha256(File f) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(Files.readAllBytes(f.toPath()));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String newestEntry(File jar) {
        long newest = 0;
        try (ZipFile zip = new ZipFile(jar)) {
            for (ZipEntry e : Collections.list(zip.entries())) {
                newest = Math.max(newest, e.getTime());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new java.text.SimpleDateFormat("yyyy-MM-dd").format(new java.util.Date(newest));
    }
}

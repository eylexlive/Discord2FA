package io.github.eylexlive.discord2fa.buildcheck;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Class-file major version of every {@code .class} in a jar (spec A1.2: read bytes 6-7, fail above 52 outside
 * {@code META-INF/versions/}). Used by {@link ShadedJarCheck} in the build and by {@code tools/check-bytecode.sh}.
 */
public final class BytecodeLevel {

    /** Java 8. */
    public static final int JAVA_8 = 52;

    private BytecodeLevel() {
    }

    /**
     * @param jar       jar to scan
     * @param maxMajor  highest allowed major version
     * @param histogram filled with major version to class count (may be null)
     * @return offending entries ("name major N"), sorted
     * @throws IOException on read failure
     */
    public static List<String> offenders(File jar, int maxMajor, Map<Integer, Integer> histogram) throws IOException {
        List<String> out = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar)) {
            for (ZipEntry e : Collections.list(zip.entries())) {
                if (!e.getName().endsWith(".class") || e.getName().startsWith("META-INF/versions/")) {
                    continue;
                }
                int major = ClassFile.majorOf(ClassPool.read(zip, e));
                if (histogram != null) {
                    histogram.merge(major, 1, Integer::sum);
                }
                if (major > maxMajor) {
                    out.add(e.getName() + " major " + major);
                }
            }
        }
        Collections.sort(out);
        return out;
    }

    /**
     * {@code BytecodeLevel <jar> [maxMajor]}: prints the histogram and every offender; exit 1 if any.
     *
     * @param args jar path, optional max major (default 52)
     * @throws IOException on read failure
     */
    public static void main(String[] args) throws IOException {
        if (args.length < 1) {
            System.err.println("usage: BytecodeLevel <jar> [maxMajor]");
            System.exit(2);
        }
        int max = args.length > 1 ? Integer.parseInt(args[1]) : JAVA_8;
        Map<Integer, Integer> histogram = new TreeMap<>();
        List<String> bad = offenders(new File(args[0]), max, histogram);
        System.out.println(args[0] + ": class-file majors " + histogram + " (52 = Java 8)");
        for (String b : bad) {
            System.out.println("  OFFENDER " + b);
        }
        System.out.println(bad.isEmpty() ? "OK: no class above major " + max : bad.size() + " offenders");
        System.exit(bad.isEmpty() ? 0 : 1);
    }
}

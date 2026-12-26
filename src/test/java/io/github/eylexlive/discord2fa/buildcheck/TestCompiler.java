package io.github.eylexlive.discord2fa.buildcheck;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Compiles small source "plants" at test time for the build-check regression tests. The test sources themselves are
 * compiled with {@code --release 8}, so a class that names Java 9+ API cannot live there; these plants are compiled
 * with {@code -source 8 -target 8} against the running (newer) JDK instead, which yields major-52 class files that
 * reference post-8 API, exactly what a library bump could ship.
 */
final class TestCompiler {

    private TestCompiler() {
    }

    /**
     * @param sources   map "pkg/Name.java" → source text
     * @param srcDir    where the sources are written
     * @param outDir    class output directory
     * @param classpath extra classpath entries (may be empty)
     * @param options   compiler options, e.g. {@code -source 8 -target 8}
     */
    static void compile(Map<String, String> sources, Path srcDir, Path outDir, List<File> classpath, String... options)
            throws IOException {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        if (javac == null) {
            throw new IllegalStateException("no system Java compiler (run the build with a JDK)");
        }
        Files.createDirectories(outDir);
        List<File> files = new ArrayList<>();
        for (Map.Entry<String, String> e : sources.entrySet()) {
            Path p = srcDir.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.write(p, e.getValue().getBytes(StandardCharsets.UTF_8));
            files.add(p.toFile());
        }
        List<String> opts = new ArrayList<>(Arrays.asList(options));
        opts.add("-Xlint:-options");
        opts.add("-d");
        opts.add(outDir.toString());
        if (!classpath.isEmpty()) {
            StringBuilder cp = new StringBuilder();
            for (File f : classpath) {
                cp.append(cp.length() == 0 ? "" : File.pathSeparator).append(f.getPath());
            }
            opts.add("-classpath");
            opts.add(cp.toString());
        }
        DiagnosticCollector<JavaFileObject> diags = new DiagnosticCollector<>();
        try (StandardJavaFileManager fm = javac.getStandardFileManager(diags, null, StandardCharsets.UTF_8)) {
            boolean ok = javac.getTask(null, fm, diags, opts, null, fm.getJavaFileObjectsFromFiles(files)).call();
            if (!ok) {
                StringBuilder sb = new StringBuilder("plant compilation failed:");
                for (Diagnostic<? extends JavaFileObject> d : diags.getDiagnostics()) {
                    sb.append('\n').append(d);
                }
                throw new IllegalStateException(sb.toString());
            }
        }
    }
}

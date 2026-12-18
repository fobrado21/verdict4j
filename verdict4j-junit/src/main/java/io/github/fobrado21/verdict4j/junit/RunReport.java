package io.github.fobrado21.verdict4j.junit;

import io.github.fobrado21.verdict4j.internal.Results;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Every comparison of one test run, kept in a Markdown file. The file is rewritten after each
 * comparison, sorted by title, so it is complete whenever the run stops and the same whatever order
 * the tests ran in. Thread-safe, for JUnit's parallel execution.
 *
 * <p>It only knows this JVM's comparisons: with several test JVMs, the last one to finish wins,
 * unless the Maven plugin gathers their results files into one report afterwards.
 */
final class RunReport {

    private final Path file;
    private final Map<String, Results.Entry> entries = new LinkedHashMap<>();
    private boolean announced;

    RunReport(Path file) {
        this.file = file;
    }

    synchronized void add(Results.Entry entry) {
        entries.put(entry.className() + "#" + entry.method(), entry);
        // A report that can't be written mustn't fail a comparison that worked; say so and go on.
        try {
            Path folder = file.toAbsolutePath().getParent();
            if (folder != null) {
                Files.createDirectories(folder);
            }
            Files.writeString(file, Results.render(entries.values()));
            if (!announced) {
                announced = true;
                System.out.println("verdict4j: report written to " + file.toAbsolutePath());
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("verdict4j: couldn't write the report to " + file + ": " + e);
        }
    }
}

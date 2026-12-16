package io.github.fobrado21.verdict4j.junit;

import io.github.fobrado21.verdict4j.ExperimentResult;
import io.github.fobrado21.verdict4j.MarkdownReport;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;

/**
 * Every comparison of one test run, kept in a Markdown file. The file is rewritten after each
 * comparison, sorted by title, so it is complete whenever the run stops and the same whatever order
 * the tests ran in. Thread-safe, for JUnit's parallel execution.
 *
 * <p>It only knows this JVM's comparisons: with several test JVMs, the last one to finish wins.
 */
final class RunReport {

    private final Path file;
    private final Map<String, ExperimentResult> results = new TreeMap<>();
    private boolean announced;

    RunReport(Path file) {
        this.file = file;
    }

    synchronized void add(Class<?> testClass, String method, ExperimentResult result) {
        String title = testClass.getSimpleName() + "." + method;
        if (results.containsKey(title)) {
            title = testClass.getName() + "." + method;
        }
        results.put(title, result);
        // A report that can't be written mustn't fail a comparison that worked; say so and go on.
        try {
            Path folder = file.toAbsolutePath().getParent();
            if (folder != null) {
                Files.createDirectories(folder);
            }
            Files.writeString(file, MarkdownReport.render(results));
            if (!announced) {
                announced = true;
                System.out.println("verdict4j: report written to " + file.toAbsolutePath());
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("verdict4j: couldn't write the report to " + file + ": " + e);
        }
    }
}

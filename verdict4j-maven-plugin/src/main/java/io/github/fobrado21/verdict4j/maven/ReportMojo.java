package io.github.fobrado21.verdict4j.maven;

import io.github.fobrado21.verdict4j.Verdict;
import io.github.fobrado21.verdict4j.internal.Results;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

/**
 * Gathers the results files of every test JVM into one Markdown report, logs a line per
 * comparison, and fails the build on the verdicts named in {@code failOn}. Runs after the tests;
 * also on its own, as {@code mvn verdict4j:report}, after a build whose tests failed.
 */
@Mojo(name = "report", defaultPhase = LifecyclePhase.VERIFY, threadSafe = true)
public class ReportMojo extends AbstractMojo {

    /** Creates the goal; Maven sets its parameters. */
    public ReportMojo() {}

    @Parameter(defaultValue = "${project.basedir}", readonly = true, required = true)
    File basedir;

    @Parameter(defaultValue = "${project.build.testOutputDirectory}", readonly = true)
    File testClasses;

    /**
     * Where the tests write their results files, relative to the project's directory: the JUnit
     * extension's setting of the same name.
     */
    @Parameter(property = "verdict4j.results.dir", defaultValue = "${project.build.directory}/verdict4j/results")
    String resultsDirectory;

    /**
     * Where the report goes, relative to the project's directory; empty for none. The default is
     * where each test JVM writes its own, which this report, gathered from all of them, replaces.
     */
    @Parameter(property = "verdict4j.report.file", defaultValue = "${project.build.directory}/verdict4j/report.md")
    String reportFile;

    /**
     * Where the report's overview goes, relative to the project's directory; empty for none: the
     * verdicts, what stopped or was skipped, and the git baselines, without a section per
     * comparison. Short enough for a pull request comment, which the GitHub action posts from it.
     */
    @Parameter(property = "verdict4j.summary.file", defaultValue = "${project.build.directory}/verdict4j/summary.md")
    String summaryFile;

    /**
     * The verdicts that fail the build, comma-separated: {@code worse}, {@code cant_tell} or
     * {@code better}. None by default: the verdicts are reported, not enforced. Once any is named, a
     * comparison that stopped before a verdict fails the build too.
     */
    @Parameter(property = "verdict4j.failOn", defaultValue = "")
    String failOn;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        Set<Verdict> failing = verdicts(failOn);
        Path directory = ResultsDirectory.resolve(basedir, resultsDirectory);
        // Without a gate verdict4j only reports, so trouble of its own (a results file that doesn't
        // read, results that may be an earlier build's, a report it can't write) is a warning: it
        // never fails a build nobody asked it to gate. With one it fails it, since a comparison left
        // out, or one an earlier build left, could decide the gate.
        boolean gate = !failing.isEmpty();
        List<Results.Entry> entries;
        try {
            entries = Results.read(directory);
        } catch (IOException e) {
            unusable(gate, "couldn't read " + directory + ": " + e, e);
            return;
        } catch (IllegalStateException e) {
            unusable(gate, e.getMessage(), e);
            return;
        }
        if (!entries.isEmpty() && !ResultsDirectory.prepared(directory)) {
            String problem = "the results in " + directory + " weren't cleared when the build started, so comparisons "
                    + "from an earlier build could be counted: add the prepare goal to the execution, beside report";
            if (gate) {
                throw new MojoExecutionException(problem);
            }
            // Every file still reads, so the report is as good as the tests' own, which it replaces.
            getLog().warn(problem + ". The build goes on, since failOn isn't set");
        }

        Map<Results.Entry, String> titles = Results.titles(entries);
        List<Results.Entry> sorted = entries.stream().sorted((a, b) -> titles.get(a).compareTo(titles.get(b))).toList();
        // Every comparison leaves a file, skipped or stopped ones too, so a gate that finds none
        // where tests ran is most likely looking where they didn't write. Not an error: a module can
        // have no comparisons at all. Where no test was compiled, an aggregator's POM say, it's sure.
        boolean testsRan = testClasses != null && testClasses.isDirectory();
        if (sorted.isEmpty() && (failing.isEmpty() || !testsRan)) {
            getLog().info("No comparison left a results file in " + directory);
        } else if (sorted.isEmpty()) {
            getLog().warn("No comparison left a results file in " + directory + ", so failOn has nothing to check. "
                    + "If tests ran, they wrote elsewhere: set verdict4j.results.dir where both the tests and the "
                    + "plugin read it (-D on the command line), and keep the tests' working directory and the build "
                    + "directory at their defaults, or results files are turned off");
        }
        for (Results.Entry entry : sorted) {
            getLog().info(titles.get(entry) + ": " + Results.line(entry));
        }

        Path report = write(reportFile, Results.render(sorted), "the report", gate);
        if (report != null) {
            getLog().info("Report written to " + report);
        }
        write(summaryFile, Results.renderSummary(sorted), "the report's summary", gate);

        List<Results.Entry> failed = Results.failing(sorted, failing);
        if (!failed.isEmpty()) {
            String list = failed.stream().map(entry -> "  " + titles.get(entry) + ": " + Results.line(entry))
                    .collect(Collectors.joining("\n"));
            throw new MojoFailureException((failed.size() == 1 ? "1 comparison fails" : failed.size() + " comparisons fail")
                    + " this build (failOn " + failOn.trim() + "):\n" + list
                    + (report == null ? "" : "\nThe report: " + report));
        }
    }

    /**
     * Results that can't be used: with a gate, the build fails; without, a warning, and a report
     * and summary that say why there are no verdicts, so nothing an earlier build wrote is taken
     * for this one's.
     */
    private void unusable(boolean gate, String problem, Exception cause) throws MojoExecutionException {
        if (gate) {
            throw new MojoExecutionException(problem, cause);
        }
        getLog().warn(problem + ". No verdict is reported, and the build goes on, since failOn isn't set");
        write(reportFile, Results.renderProblem(problem, true), "the report", false);
        write(summaryFile, Results.renderProblem(problem, false), "the report's summary", false);
    }

    /**
     * Writes {@code text} to the file set, relative to the project's directory; none when it's empty.
     * A file that can't be written fails the build only with a gate.
     */
    private Path write(String setting, String text, String what, boolean gate) throws MojoExecutionException {
        if (setting == null || setting.isBlank()) {
            return null;
        }
        Path path = Path.of(setting.trim());
        Path file = path.isAbsolute() ? path : basedir.toPath().resolve(path);
        try {
            Path folder = file.toAbsolutePath().getParent();
            if (folder != null) {
                Files.createDirectories(folder);
            }
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            if (gate) {
                throw new MojoExecutionException("couldn't write " + what + " to " + file + ": " + e, e);
            }
            getLog().warn("couldn't write " + what + " to " + file + ": " + e);
            return null;
        }
        return file;
    }

    /** The verdicts in {@code setting}, by name, in any case: {@code worse}, {@code cant_tell}, {@code better}. */
    static Set<Verdict> verdicts(String setting) throws MojoExecutionException {
        Set<Verdict> verdicts = EnumSet.noneOf(Verdict.class);
        if (setting == null) {
            return verdicts;
        }
        for (String name : setting.split(",")) {
            String trimmed = name.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                verdicts.add(Verdict.valueOf(trimmed.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                throw new MojoExecutionException("failOn takes worse, cant_tell or better, comma-separated; got \""
                        + trimmed + "\"");
            }
        }
        return verdicts;
    }
}

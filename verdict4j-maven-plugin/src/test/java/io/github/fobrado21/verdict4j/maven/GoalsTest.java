package io.github.fobrado21.verdict4j.maven;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.Experiment;
import io.github.fobrado21.verdict4j.ExperimentResult;
import io.github.fobrado21.verdict4j.Verdict;
import io.github.fobrado21.verdict4j.internal.Results;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.logging.SystemStreamLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GoalsTest {

    private static final List<Case> CASES = IntStream.range(0, 20)
            .mapToObj(i -> Case.of("c-" + i, "input " + i, Map.of("n", String.valueOf(i))))
            .toList();

    @TempDir
    Path project;

    private final List<String> logged = new ArrayList<>();
    private final List<String> warned = new ArrayList<>();

    static final class Orders {}

    static final class Replies {}

    // --- prepare ---------------------------------------------------------------------------------

    @Test
    void prepareClearsAnEarlierBuildsResultsAndLeavesItsMarker() throws Exception {
        Path dir = results();
        Results.write(dir, Results.skipped(Orders.class, "old", "why", null));
        Path temp = Files.writeString(dir.resolve("Orders.old-0123456789ab.json.42.tmp"), "{");
        Files.writeString(dir.resolve(ResultsDirectory.MARKER), "an earlier build's");

        prepare().execute();

        assertEquals(List.of(ResultsDirectory.MARKER), names(dir));
        assertFalse(Files.exists(temp));
        assertTrue(logged.contains("Removed 1 results file of an earlier build from " + dir), logged.toString());
    }

    @Test
    void prepareCreatesTheDirectory() throws Exception {
        prepare().execute();

        assertEquals(List.of(ResultsDirectory.MARKER), names(results()));
        assertEquals(List.of(), logged);
    }

    // Pointed at a directory of other files, say target itself, clearing would delete them.
    @Test
    void prepareRefusesADirectoryHoldingOtherFiles() throws Exception {
        Path dir = results();
        Results.write(dir, Results.skipped(Orders.class, "old", "why", null));
        Files.writeString(dir.resolve("notes.txt"), "mine");
        Files.createDirectories(dir.resolve("classes"));

        MojoExecutionException e = assertThrows(MojoExecutionException.class, () -> prepare().execute());

        assertEquals(dir + " holds files verdict4j didn't write (classes, notes.txt), so it isn't cleared: "
                + "set verdict4j.results.dir to a directory of its own", e.getMessage());
        assertEquals(3, names(dir).size());
    }

    @Test
    void anEmptyResultsDirectoryIsAMistake() {
        PrepareMojo prepare = prepare();
        prepare.resultsDirectory = " ";

        MojoExecutionException e = assertThrows(MojoExecutionException.class, prepare::execute);

        assertTrue(e.getMessage().startsWith("verdict4j.results.dir is empty"), e.getMessage());
    }

    // --- report ----------------------------------------------------------------------------------

    @Test
    void reportGathersEveryComparisonIntoOneReport() throws Exception {
        prepare().execute();
        List<Results.Entry> entries = List.of(
                Results.compared(Replies.class, "better", better(), null),
                Results.compared(Orders.class, "same", same(), null),
                Results.skipped(Orders.class, "skipped", "unchanged since HEAD at 6f763d6 (prompts/a.txt)", null));
        for (Results.Entry entry : entries) {
            Results.write(results(), entry);
        }

        report().execute();

        assertEquals(Results.render(entries), Files.readString(project.resolve("target/verdict4j/report.md")));
        assertEquals(Results.renderSummary(entries), Files.readString(project.resolve("target/verdict4j/summary.md")));
        assertEquals(List.of(
                "Orders.same: can't tell yet: 100.0% -> 100.0% of runs passed, +0.0 points, 95% interval +0.0 to +0.0",
                "Orders.skipped: skipped: unchanged since HEAD at 6f763d6 (prompts/a.txt)",
                "Replies.better: better: 0.0% -> 100.0% of runs passed, +100.0 points, 95% interval +100.0 to +100.0",
                "Report written to " + project.resolve("target/verdict4j/report.md")), logged);
    }

    // Reported, not enforced, unless asked: as in JUnit.
    @Test
    void byDefaultNoVerdictFailsTheBuild() throws Exception {
        prepare().execute();
        Results.write(results(), Results.compared(Orders.class, "worse", worse(), null));
        Results.write(results(), Results.stopped(Orders.class, "stopped", "run 1 failed", null));

        report().execute();
    }

    @Test
    void failOnFailsTheBuildAfterWritingTheReport() throws Exception {
        prepare().execute();
        Results.write(results(), Results.compared(Orders.class, "worse", worse(), null));
        Results.write(results(), Results.compared(Orders.class, "better", better(), null));
        Results.write(results(), Results.stopped(Orders.class, "stopped", "run 1 failed: timeout\nat line 2", null));
        ReportMojo report = report();
        report.failOn = "worse";

        MojoFailureException e = assertThrows(MojoFailureException.class, report::execute);

        assertEquals("""
                2 comparisons fail this build (failOn worse):
                  Orders.stopped: stopped: run 1 failed: timeout
                  Orders.worse: worse: 100.0% -> 0.0% of runs passed, -100.0 points, 95% interval -100.0 to -100.0
                The report:\s""" + project.resolve("target/verdict4j/report.md"), e.getMessage());
        assertTrue(Files.readString(project.resolve("target/verdict4j/report.md")).contains("| `Orders.worse` |"));
    }

    // A parent POM in a multi-module build compiles no tests: nothing is amiss there.
    @Test
    void aGateWhereNoTestWasCompiledDoesntWarn() throws Exception {
        ReportMojo report = report();
        report.failOn = "worse";

        report.execute();

        assertEquals(List.of(), warned);
        assertEquals("No comparison left a results file in " + results(), logged.get(0));
    }

    @Test
    void failOnNamesVerdictsInAnyCase() throws Exception {
        assertEquals(EnumSet.of(Verdict.WORSE, Verdict.CANT_TELL), ReportMojo.verdicts(" WORSE, cant_tell ,"));
        assertEquals(EnumSet.noneOf(Verdict.class), ReportMojo.verdicts(null));
        assertEquals(EnumSet.noneOf(Verdict.class), ReportMojo.verdicts(""));

        MojoExecutionException e = assertThrows(MojoExecutionException.class, () -> ReportMojo.verdicts("worse,bad"));
        assertEquals("failOn takes worse, cant_tell or better, comma-separated; got \"bad\"", e.getMessage());
    }

    // Without the prepare goal, a comparison renamed since an earlier build, or left out with
    // -Dtest, would still be counted.
    @Test
    void aGateRefusesResultsThatWerentClearedWhenTheBuildStarted() throws Exception {
        Results.write(results(), Results.compared(Orders.class, "worse", worse(), null));
        ReportMojo report = report();
        report.failOn = "worse";

        MojoExecutionException e = assertThrows(MojoExecutionException.class, report::execute);

        assertEquals("the results in " + results() + " weren't cleared when the build started, so comparisons from "
                + "an earlier build could be counted: add the prepare goal to the execution, beside report", e.getMessage());
    }

    // Without a gate, nobody asked verdict4j to fail the build, so its own trouble doesn't: it warns,
    // and the report says why there are no verdicts rather than show an earlier build's.
    @Test
    void withoutAGateResultsThatWerentClearedAreAWarning() throws Exception {
        Results.write(results(), Results.compared(Orders.class, "worse", worse(), null));

        report().execute();

        String problem = "the results in " + results() + " weren't cleared when the build started, so comparisons "
                + "from an earlier build could be counted: add the prepare goal to the execution, beside report";
        assertEquals(List.of(problem + ". No verdict is reported, and the build goes on, since failOn isn't set"), warned);
        assertEquals("# verdict4j report\n\n> **Warning:** no verdicts here, because verdict4j couldn't use the results "
                + "its tests left: `" + problem + "`\n", Files.readString(project.resolve("target/verdict4j/report.md")));
        assertEquals("> **Warning:** no verdicts here, because verdict4j couldn't use the results its tests left: `"
                + problem + "`\n", Files.readString(project.resolve("target/verdict4j/summary.md")));
    }

    // -DskipTests, or no comparison at all: nothing to report, nothing to fail.
    @Test
    void reportSaysWhenNoComparisonRan() throws Exception {
        report().execute();

        assertEquals("No comparison left a results file in " + results(), logged.get(0));
        assertEquals("# verdict4j report\n\nNo comparisons ran.\n",
                Files.readString(project.resolve("target/verdict4j/report.md")));
    }

    // A gate with nothing to check is most likely looking where the tests didn't write: say so
    // loudly, but don't fail, since a module may have no comparisons at all.
    @Test
    void aGateThatFindsNoResultsWarns() throws Exception {
        ReportMojo report = report();
        report.failOn = "worse";
        Files.createDirectories(project.resolve("target/test-classes"));

        report.execute();

        assertTrue(warned.get(0).startsWith("No comparison left a results file in " + results()
                + ", so failOn has nothing to check. If tests ran, they wrote elsewhere: set verdict4j.results.dir"),
                warned.toString());
    }

    @Test
    void aResultsFileThatDoesntReadFailsAGate() throws Exception {
        prepare().execute();
        Files.writeString(results().resolve("broken.json"), "{");
        ReportMojo report = report();
        report.failOn = "worse";

        MojoExecutionException e = assertThrows(MojoExecutionException.class, report::execute);

        assertTrue(e.getMessage().startsWith("couldn't read the results file " + results().resolve("broken.json")),
                e.getMessage());
    }

    @Test
    void withoutAGateAResultsFileThatDoesntReadIsAWarning() throws Exception {
        prepare().execute();
        Results.write(results(), Results.compared(Orders.class, "better", better(), null));
        Files.writeString(results().resolve("broken.json"), "{");

        report().execute();

        assertTrue(warned.get(0).startsWith("couldn't read the results file " + results().resolve("broken.json")),
                warned.toString());
        String summary = Files.readString(project.resolve("target/verdict4j/summary.md"));
        assertTrue(summary.startsWith("> **Warning:** no verdicts here"), summary);
        assertFalse(summary.contains("Orders.better"), summary);
    }

    @Test
    void aReportThatCantBeWrittenFailsOnlyAGate() throws Exception {
        prepare().execute();
        Results.write(results(), Results.compared(Orders.class, "better", better(), null));
        Path aFile = Files.writeString(project.resolve("a-file"), "not a folder");
        ReportMojo report = report();
        report.reportFile = aFile.resolve("report.md").toString();

        report.execute();

        assertTrue(warned.get(0).startsWith("couldn't write the report to " + aFile.resolve("report.md")), warned.toString());
        assertTrue(Files.exists(project.resolve("target/verdict4j/summary.md")));

        report.failOn = "worse";
        MojoExecutionException e = assertThrows(MojoExecutionException.class, report::execute);
        assertTrue(e.getMessage().startsWith("couldn't write the report to "), e.getMessage());
    }

    @Test
    void anEmptyFileSettingTurnsThatFileOff() throws Exception {
        prepare().execute();
        Results.write(results(), Results.compared(Orders.class, "better", better(), null));
        ReportMojo report = report();
        report.reportFile = "";

        report.execute();

        assertFalse(Files.exists(project.resolve("target/verdict4j/report.md")));
        assertTrue(Files.exists(project.resolve("target/verdict4j/summary.md")));

        report.reportFile = project.resolve("target/verdict4j/report.md").toString();
        report.summaryFile = " ";
        Files.delete(project.resolve("target/verdict4j/summary.md"));
        report.execute();

        assertTrue(Files.exists(project.resolve("target/verdict4j/report.md")));
        assertFalse(Files.exists(project.resolve("target/verdict4j/summary.md")));
    }

    @Test
    void relativePathsAreTheProjectDirectorys() throws Exception {
        PrepareMojo prepare = prepare();
        prepare.resultsDirectory = "out/results";
        prepare.execute();
        Results.write(project.resolve("out/results"), Results.compared(Orders.class, "better", better(), null));
        ReportMojo report = report();
        report.resultsDirectory = "out/results";
        report.reportFile = "out/report.md";

        report.execute();

        assertTrue(Files.readString(project.resolve("out/report.md")).contains("| `Orders.better` |"));
    }

    private Path results() {
        return project.resolve("target/verdict4j/results");
    }

    private PrepareMojo prepare() {
        PrepareMojo prepare = new PrepareMojo();
        prepare.basedir = project.toFile();
        prepare.resultsDirectory = results().toString();
        prepare.setLog(log());
        return prepare;
    }

    private ReportMojo report() {
        ReportMojo report = new ReportMojo();
        report.basedir = project.toFile();
        report.resultsDirectory = results().toString();
        report.reportFile = project.resolve("target/verdict4j/report.md").toString();
        report.summaryFile = project.resolve("target/verdict4j/summary.md").toString();
        report.testClasses = project.resolve("target/test-classes").toFile();
        report.setLog(log());
        return report;
    }

    private SystemStreamLog log() {
        return new SystemStreamLog() {
            @Override
            public void info(CharSequence content) {
                logged.add(content.toString());
            }

            @Override
            public void warn(CharSequence content) {
                warned.add(content.toString());
            }
        };
    }

    private static List<String> names(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    // Every case moves by the same amount, so the interval is exact.
    private static ExperimentResult better() {
        return Experiment.of(CASES).withRuns(2).compare("old", "new", (c, version) -> {
            if (version.equals("old")) {
                throw new AssertionError("the old version fails");
            }
        });
    }

    private static ExperimentResult worse() {
        return Experiment.of(CASES).withRuns(2).compare("old", "new", (c, version) -> {
            if (version.equals("new")) {
                throw new AssertionError("the new version fails");
            }
        });
    }

    private static ExperimentResult same() {
        return Experiment.of(CASES).withRuns(2).compare("old", "new", (c, version) -> { });
    }
}

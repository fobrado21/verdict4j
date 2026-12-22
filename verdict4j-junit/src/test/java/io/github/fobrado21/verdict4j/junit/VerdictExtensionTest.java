package io.github.fobrado21.verdict4j.junit;

import static io.github.fobrado21.verdict4j.Checks.check;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.Model;
import io.github.fobrado21.verdict4j.ModelResponse;
import io.github.fobrado21.verdict4j.Price;
import io.github.fobrado21.verdict4j.PromptFile;
import io.github.fobrado21.verdict4j.PromptUnderTest;
import io.github.fobrado21.verdict4j.RunFailedException;
import io.github.fobrado21.verdict4j.Verdict;
import io.github.fobrado21.verdict4j.fake.FakeModel;
import io.github.fobrado21.verdict4j.internal.Results;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtensionConfigurationException;
import org.junit.jupiter.api.extension.ParameterResolutionException;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.reporting.ReportEntry;
import org.junit.platform.testkit.engine.EngineTestKit;
import org.junit.platform.testkit.engine.Events;

/**
 * Runs small fixture classes through JUnit's own engine and checks what came out. The fixtures are
 * nested classes, so Surefire doesn't run them on their own; every test below asserts that its
 * fixture's test actually started.
 */
class VerdictExtensionTest {

    @Test
    void aBetterCandidatePassesAndReportsTheVerdict() {
        Events events = run(BetterCandidate.class);

        events.assertStatistics(stats -> stats.started(1).succeeded(1));
        String report = report(events);
        assertTrue(report.startsWith("40 cases, 5 runs each\n"), report);
        assertTrue(report.contains("\nverdict    better"), report);
    }

    @Test
    void aWorseCandidateFailsWhenAskedTo() {
        Events events = run(WorseCandidateFailsOnWorse.class);

        events.assertStatistics(stats -> stats.started(1).failed(1));
        Throwable failure = failure(events);
        assertInstanceOf(AssertionError.class, failure);
        assertTrue(failure.getMessage().startsWith("the verdict is \"worse\", which this test fails on\n40 cases"),
                failure.getMessage());
        assertTrue(failure.getMessage().contains("\ngot worse  order-"), failure.getMessage());
    }

    // By default the verdict is reported, not enforced: with no real change, "worse" still comes up
    // now and then, and a build that fails at random teaches people to ignore it.
    @Test
    void byDefaultAWorseCandidateIsReportedButPasses() {
        Events events = run(WorseCandidateReportOnly.class);

        events.assertStatistics(stats -> stats.started(1).succeeded(1));
        assertTrue(report(events).contains("\nverdict    worse"), report(events));
    }

    @Test
    void identicalVersionsPassWithCantTell() {
        Events events = run(SameVersions.class);

        events.assertStatistics(stats -> stats.started(1).succeeded(1));
        assertTrue(report(events).contains("\nverdict    can't tell yet"), report(events));
    }

    // A check that can never pass (a typo, a wrong expected value) would otherwise read as
    // "can't tell" forever.
    @Test
    void aTestWhereEveryRunFailsIsReportedAsBroken() {
        Events events = run(EveryRunFails.class);

        events.assertStatistics(stats -> stats.started(1).failed(1));
        String message = failure(events).getMessage();
        assertTrue(message.startsWith("every run failed on both sides, so the test itself is probably broken\n"), message);
        assertTrue(message.contains("First failure (order-1): expected the answer to contain \"refund\""), message);
    }

    @Test
    void runsEveryCaseTheGivenNumberOfTimesOnBothVersions() {
        CountsRuns.CALLS.clear();
        CountsRuns.BEFORE_EACH.set(0);

        run(CountsRuns.class).assertStatistics(stats -> stats.started(1).succeeded(1));

        assertEquals(80, CountsRuns.CALLS.size());
        assertTrue(CountsRuns.CALLS.values().stream().allMatch(count -> count.get() == 3), CountsRuns.CALLS.toString());
        assertEquals(1, CountsRuns.BEFORE_EACH.get(), "@BeforeEach runs once around all the runs");
    }

    // The barrier opens only when four runs are in flight at once.
    @Test
    void runsCallsInParallelWhenAsked() {
        RunsInParallel.MOST_AT_ONCE.set(0);

        run(RunsInParallel.class).assertStatistics(stats -> stats.started(1).succeeded(1));

        assertEquals(4, RunsInParallel.MOST_AT_ONCE.get());
    }

    @Test
    void versionsCanComeFromInstanceMethods() {
        run(InstanceVersions.class).assertStatistics(stats -> stats.started(1).succeeded(1));
    }

    @Test
    void aBrokenModelCallStopsTheComparisonAndNamesTheCase() {
        Events events = run(ModelCallFails.class);

        events.assertStatistics(stats -> stats.started(1).failed(1));
        Throwable failure = failure(events);
        assertInstanceOf(RunFailedException.class, failure);
        assertEquals("candidate run 1 of 5 failed for case \"order-3\"", failure.getMessage());
        assertInstanceOf(UncheckedIOException.class, failure.getCause());
    }

    // Real-model tests are opt-in, typically with assumeTrue(apiKey != null). An assumption that
    // fails must skip the test, wherever it is, not fail it.
    @Test
    void aFailedAssumptionInTheMethodSkipsTheTest() {
        run(AssumptionInBody.class).assertStatistics(stats -> stats.started(1).aborted(1).failed(0));
    }

    @Test
    void aFailedAssumptionInAVersionMethodSkipsTheTest() {
        run(AssumptionInBaseline.class).assertStatistics(stats -> stats.started(1).aborted(1).failed(0));
    }

    // Model calls cost money, so a comparison that can't give a verdict must fail before the first.
    @Test
    void tooFewCasesFailBeforeAnyModelCall() {
        TooFewCases.CALLS.set(0);

        assertEquals("cases/few.jsonl: need at least 10 cases to compare, got 5",
                configurationProblem(TooFewCases.class));
        assertEquals(0, TooFewCases.CALLS.get());
    }

    @Test
    void explainsAMissingCaseFile() {
        assertEquals("case file cases/missing.jsonl isn't on the test classpath; put it under "
                + "src/test/resources/cases/missing.jsonl", configurationProblem(MissingCaseFile.class));
    }

    @Test
    void explainsAMissingBaseline() {
        assertEquals("NoBaseline needs a method annotated @Baseline that returns the baseline version, or "
                + "verdict4j.baseline.ref set to a git ref, such as origin/main, to compare the @Candidate with its "
                + "files at that ref", configurationProblem(NoBaseline.class));
    }

    @Test
    void explainsTwoBaselines() {
        String problem = configurationProblem(TwoBaselines.class);

        assertTrue(problem.startsWith("TwoBaselines has more than one @Baseline method: "), problem);
    }

    @Test
    void explainsAVersionOfTheWrongType() {
        assertEquals("answers takes a String, but @Baseline returned a PromptUnderTest",
                configurationProblem(WrongVersionType.class));
    }

    @Test
    void explainsAMethodWithTheWrongParameters() {
        Events events = run(WrongParameters.class);

        events.assertStatistics(stats -> stats.started(1).failed(1));
        Throwable failure = failure(events);
        assertInstanceOf(ParameterResolutionException.class, failure);
        assertEquals("answers must take the case and the version, as in answers(Case c, PromptUnderTest reply), "
                + "or a Score as well to record a number for each run: answers(Case c, PromptUnderTest reply, Score score)",
                failure.getMessage());
    }

    // A @Test method can't return a value (JUnit 5.10 skips it, 6 warns), so a score comes through
    // a Score parameter.
    @Test
    void aMethodWithAScoreComparesAverageScores() {
        Events events = run(ScoredBetter.class);

        events.assertStatistics(stats -> stats.started(1).succeeded(1));
        String report = report(events);
        assertTrue(report.contains("\nbaseline   3.00 average score\ncandidate  4.00 average score\n"), report);
        assertTrue(report.contains("\nverdict    better"), report);
    }

    @Test
    void aRunThatRecordsNoScoreStopsTheComparison() {
        Events events = run(ScoredRecordsNothing.class);

        events.assertStatistics(stats -> stats.started(1).failed(1));
        Throwable failure = failure(events);
        assertTrue(failure.getMessage().contains("failed for case \"order-1\""), failure.getMessage());
        assertTrue(failure.getCause().getMessage().contains("tone recorded no score"), failure.getCause().getMessage());
    }

    @Test
    void aRunThatRecordsTwoScoresStopsTheComparison() {
        Events events = run(ScoredRecordsTwice.class);

        events.assertStatistics(stats -> stats.started(1).failed(1));
        assertTrue(failure(events).getCause().getMessage().contains("already recorded"),
                failure(events).getCause().getMessage());
    }

    @Test
    void aWorseScoreFailsWhenAskedTo() {
        Events events = run(ScoredWorseFailsOnWorse.class);

        events.assertStatistics(stats -> stats.started(1).failed(1));
        assertTrue(failure(events).getMessage().contains("worse"), failure(events).getMessage());
    }

    static class ScoredBetter {
        @Baseline
        static String before() {
            return "old";
        }

        @Candidate
        static String after() {
            return "new";
        }

        @Cases(value = "cases/orders.jsonl", runs = 2)
        void tone(Case c, String version, Score score) {
            score.record(version.equals("old") ? 3 : 4);
        }
    }

    static class ScoredRecordsNothing {
        @Baseline
        static String before() {
            return "old";
        }

        @Candidate
        static String after() {
            return "new";
        }

        @Cases(value = "cases/orders.jsonl", runs = 2)
        void tone(Case c, String version, Score score) {}
    }

    static class ScoredRecordsTwice {
        @Baseline
        static String before() {
            return "old";
        }

        @Candidate
        static String after() {
            return "new";
        }

        @Cases(value = "cases/orders.jsonl", runs = 2)
        void tone(Case c, String version, Score score) {
            score.record(3);
            score.record(4);
        }
    }

    static class ScoredWorseFailsOnWorse {
        @Baseline
        static String before() {
            return "old";
        }

        @Candidate
        static String after() {
            return "new";
        }

        @Cases(value = "cases/orders.jsonl", runs = 2, failOn = Verdict.WORSE)
        void tone(Case c, String version, Score score) {
            score.record(version.equals("old") ? 4 : 3);
        }
    }

    // One report for the whole run, sorted by title, so it reads the same whatever order tests ran in.
    @Test
    void writesOneMarkdownReportForTheWholeRun(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("reports/verdict4j.md");

        EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.report.file", file.toString())
                .selectors(selectClass(SameVersions.class), selectClass(BetterCandidate.class))
                .execute().testEvents().assertStatistics(stats -> stats.started(2).succeeded(2));

        String report = Files.readString(file);
        assertTrue(report.startsWith("# verdict4j report\n"), report);
        int better = report.indexOf("| `BetterCandidate.answersWithTheOrderNumber` |");
        int same = report.indexOf("| `SameVersions.answersWithTheOrderNumber` |");
        assertTrue(better > 0 && same > better, report);
        assertTrue(report.contains("## `BetterCandidate.answersWithTheOrderNumber`\n\n✅ **better**"), report);
    }

    // Writing a report must never turn a passing comparison into a failing test.
    @Test
    void aReportThatCannotBeWrittenDoesNotFailTheTest(@TempDir Path dir) throws IOException {
        Path aFile = Files.writeString(dir.resolve("a-file"), "not a folder");

        EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.report.file", aFile.resolve("report.md").toString())
                .selectors(selectClass(SameVersions.class))
                .execute().testEvents().assertStatistics(stats -> stats.started(1).succeeded(1));
    }

    // Every comparison leaves a results file for the Maven plugin, whatever became of it: a
    // gathered report can't look clean while a test failed.
    @Test
    void everyComparisonLeavesAResultsFile(@TempDir Path dir) throws IOException {
        EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.report.file", "")
                .configurationParameter("verdict4j.results.dir", dir.toString())
                .selectors(selectClass(BetterCandidate.class), selectClass(WorseCandidateFailsOnWorse.class),
                        selectClass(ModelCallFails.class), selectClass(AssumptionInBody.class),
                        selectClass(MissingCaseFile.class))
                .execute().testEvents().assertStatistics(stats -> stats.started(5).succeeded(1).failed(3).aborted(1));

        Map<String, Results.Entry> entries = Results.read(dir).stream()
                .collect(Collectors.toMap(Results.Entry::simpleName, entry -> entry));
        assertEquals(5, entries.size(), entries.keySet().toString());

        Results.Entry better = entries.get("BetterCandidate");
        assertEquals(Results.Outcome.COMPARED, better.outcome());
        assertEquals(BetterCandidate.class.getName(), better.className());
        assertEquals("answersWithTheOrderNumber", better.method());
        assertEquals(Verdict.BETTER, better.verdict());
        assertNull(better.baseline());

        // A verdict the test fails on is still a verdict, not a comparison that stopped.
        assertEquals(Verdict.WORSE, entries.get("WorseCandidateFailsOnWorse").verdict());

        Results.Entry stopped = entries.get("ModelCallFails");
        assertEquals(Results.Outcome.STOPPED, stopped.outcome());
        assertTrue(stopped.reason().contains("connection reset"), stopped.reason());

        Results.Entry skipped = entries.get("AssumptionInBody");
        assertEquals(Results.Outcome.SKIPPED, skipped.outcome());
        assertEquals("Assumption failed: no API key", skipped.reason());

        Results.Entry misconfigured = entries.get("MissingCaseFile");
        assertEquals(Results.Outcome.STOPPED, misconfigured.outcome());
        assertTrue(misconfigured.reason().startsWith("case file cases/missing.jsonl isn't on the test classpath"),
                misconfigured.reason());
    }

    @Test
    void theRunsReportListsWhatStoppedOrWasSkipped(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("report.md");

        EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.report.file", file.toString())
                .configurationParameter("verdict4j.results.dir", "")
                .selectors(selectClass(BetterCandidate.class), selectClass(ModelCallFails.class),
                        selectClass(AssumptionInBody.class))
                .execute().testEvents().assertStatistics(stats -> stats.started(3));

        String report = Files.readString(file);
        assertTrue(report.contains("\nStopped before a verdict:\n\n| Comparison | Why |\n|---|---|\n| `ModelCallFails."), report);
        assertTrue(report.contains("\nSkipped:\n\n| Comparison | Why |\n|---|---|\n| `AssumptionInBody.needsAnApiKey` | `Assumption failed: no API key` |\n"),
                report);
        assertEquals(1, report.split("\n## ", -1).length - 1, report);
    }

    @Test
    void aComparisonWithAGitBaselineNamesIt(@TempDir Path repo, @TempDir Path dir) throws IOException {
        String head = repoWithPrompt(repo, "Answer.\n", FROM_GIT_PROMPT);

        EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.report.file", "")
                .configurationParameter("verdict4j.results.dir", dir.toString())
                .configurationParameter("verdict4j.baseline.ref", "HEAD")
                .configurationParameter("verdict4j.baseline.dir", repo.toString())
                .selectors(selectClass(FromGit.class)).execute().testEvents()
                .assertStatistics(stats -> stats.started(1).succeeded(1));

        Results.Entry entry = Results.read(dir).get(0);
        assertEquals(Results.Outcome.COMPARED, entry.outcome());
        assertEquals("HEAD at " + head, entry.baseline());
    }

    @Test
    void aSkippedComparisonSaysWhyInItsResultsFile(@TempDir Path repo, @TempDir Path dir) throws IOException {
        String head = repoWithPrompt(repo, FROM_GIT_PROMPT, FROM_GIT_PROMPT);

        EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.report.file", "")
                .configurationParameter("verdict4j.results.dir", dir.toString())
                .configurationParameter("verdict4j.baseline.ref", "HEAD")
                .configurationParameter("verdict4j.baseline.dir", repo.toString())
                .selectors(selectClass(FromGit.class)).execute().testEvents()
                .assertStatistics(stats -> stats.started(1).aborted(1));

        Results.Entry entry = Results.read(dir).get(0);
        assertEquals(Results.Outcome.SKIPPED, entry.outcome());
        assertEquals("unchanged since HEAD at " + head + " (prompts/from-git.txt), so there's nothing to compare",
                entry.reason());
        assertEquals("HEAD at " + head, entry.baseline());
    }

    // The results directory can be a file, or anything else that can't be written: a warning,
    // never a failed test.
    @Test
    void aResultsFileThatCannotBeWrittenDoesNotFailTheTest(@TempDir Path dir) throws IOException {
        Path aFile = Files.writeString(dir.resolve("a-file"), "not a folder");

        EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.report.file", "")
                .configurationParameter("verdict4j.results.dir", aFile.toString())
                .selectors(selectClass(SameVersions.class))
                .execute().testEvents().assertStatistics(stats -> stats.started(1).succeeded(1));
    }

    // A build that fails on "worse" with many comparisons can ask for stronger evidence from each.
    @Test
    void aRunWideLevelSetsEveryInterval(@TempDir Path dir) throws IOException {
        Events events = EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.report.file", "")
                .configurationParameter("verdict4j.results.dir", dir.toString())
                .configurationParameter("verdict4j.level", " 0.99 ")
                .selectors(selectClass(BetterCandidate.class)).execute().testEvents();

        events.assertStatistics(stats -> stats.started(1).succeeded(1));
        assertTrue(report(events).contains(" points, 99% interval "), report(events));
        assertEquals(0.99, Results.read(dir).get(0).comparison().interval().level());
    }

    @Test
    void aLevelThatIsntAShareIsAConfigurationError() {
        Events events = EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.report.file", "")
                .configurationParameter("verdict4j.results.dir", "")
                .configurationParameter("verdict4j.level", "99")
                .selectors(selectClass(BetterCandidate.class)).execute().testEvents();

        events.assertStatistics(stats -> stats.started(1).failed(1));
        assertInstanceOf(ExtensionConfigurationException.class, failure(events));
        assertEquals("verdict4j.level must be a number between 0 and 1, such as 0.99; got \"99\"",
                failure(events).getMessage());
    }

    @Test
    void resultsGoToTargetByDefaultAndAnEmptySettingTurnsThemOff() {
        assertEquals(Optional.of(Path.of("target/verdict4j/results")), VerdictExtension.resultsDir(Optional.empty(), false));
        assertEquals(Optional.of(Path.of("out/results")), VerdictExtension.resultsDir(Optional.of("out/results"), false));
        assertEquals(Optional.empty(), VerdictExtension.resultsDir(Optional.of(" "), false));
    }

    @Test
    void theReportGoesToTargetByDefaultAndAnEmptySettingTurnsItOff() {
        assertEquals(Optional.of(Path.of("target/verdict4j/report.md")), VerdictExtension.reportFile(Optional.empty(), false));
        assertEquals(Optional.of(Path.of("out/r.md")), VerdictExtension.reportFile(Optional.of("out/r.md"), false));
        assertEquals(Optional.empty(), VerdictExtension.reportFile(Optional.of(""), false));
        assertEquals(Optional.empty(), VerdictExtension.reportFile(Optional.of("  "), false));
    }

    @Test
    void underGradleTheyGoToBuildAndASettingStillWins() {
        assertEquals(Optional.of(Path.of("build/verdict4j/results")), VerdictExtension.resultsDir(Optional.empty(), true));
        assertEquals(Optional.of(Path.of("build/verdict4j/report.md")), VerdictExtension.reportFile(Optional.empty(), true));
        assertEquals(Optional.of(Path.of("out/results")), VerdictExtension.resultsDir(Optional.of("out/results"), true));
        assertEquals(Optional.empty(), VerdictExtension.reportFile(Optional.of(""), true));
    }

    @Test
    void thisBuildIsntGradle() {
        // Surefire runs these tests, so the defaults without an argument must be Maven's.
        assertEquals(Optional.of(Path.of("target/verdict4j/results")), VerdictExtension.resultsDir(Optional.empty()));
    }

    // A field trial's request hung and held the build: with a run timeout, the comparison stops,
    // names the run, and leaves a results file saying so.
    @Test
    void aRunThatTakesTooLongStopsTheComparison(@TempDir Path dir) throws IOException {
        Events events = EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.report.file", "")
                .configurationParameter("verdict4j.results.dir", dir.toString())
                .configurationParameter("verdict4j.run.timeout", "200 ms")
                .selectors(selectClass(HangsOnOneCase.class)).execute().testEvents();

        events.assertStatistics(stats -> stats.started(1).failed(1));
        assertInstanceOf(RunFailedException.class, failure(events));
        assertEquals("candidate run 1 of 1 for case \"order-3\" took longer than 200 ms, the run timeout, so the "
                + "comparison stopped", failure(events).getMessage());
        Results.Entry entry = Results.read(dir).get(0);
        assertEquals(Results.Outcome.STOPPED, entry.outcome());
        assertTrue(entry.reason().startsWith("candidate run 1 of 1 for case \"order-3\" took longer than 200 ms"),
                entry.reason());
    }

    @Test
    void readsTheRunTimeoutWithItsUnit() {
        assertEquals(Optional.empty(), VerdictExtension.runTimeout(Optional.empty()));
        assertEquals(Optional.empty(), VerdictExtension.runTimeout(Optional.of(" ")));
        assertEquals(Optional.of(Duration.ofMillis(200)), VerdictExtension.runTimeout(Optional.of("200ms")));
        assertEquals(Optional.of(Duration.ofSeconds(90)), VerdictExtension.runTimeout(Optional.of("90 s")));
        assertEquals(Optional.of(Duration.ofMinutes(5)), VerdictExtension.runTimeout(Optional.of("5 m")));
        assertEquals(Optional.of(Duration.ofMinutes(5)), VerdictExtension.runTimeout(Optional.of(" 5 MIN ")));
        assertEquals(Optional.of(Duration.ofHours(2)), VerdictExtension.runTimeout(Optional.of("2 h")));
        for (String wrong : List.of("300", "0 s", "-5 s", "1.5 m", "5 minutes", "PT5M")) {
            ExtensionConfigurationException e = org.junit.jupiter.api.Assertions.assertThrows(
                    ExtensionConfigurationException.class, () -> VerdictExtension.runTimeout(Optional.of(wrong)), wrong);
            assertEquals("verdict4j.run.timeout must be a whole number and a unit, ms, s, m (or min) or h, such as "
                    + "\"90 s\" or \"5 m\"; got \"" + wrong + "\"", e.getMessage());
        }
    }

    // JUnit's own @Timeout already bounds a whole comparison: the README says so, and this keeps it true.
    @Test
    void junitsTimeoutBoundsTheWholeComparison() {
        long start = System.nanoTime();
        Events events = EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.report.file", "")
                .configurationParameter("verdict4j.results.dir", "")
                .selectors(selectClass(WholeComparisonTimesOut.class)).execute().testEvents();

        events.assertStatistics(stats -> stats.started(1).failed(1));
        assertInstanceOf(java.util.concurrent.TimeoutException.class, failure(events));
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(20), "it waited for the hung run");
    }

    // Results files are verdict4j's own bookkeeping: one that can't be written never fails a test
    // that passed, and never takes the place of the error a test failed with.
    @Test
    void aResultsFileThatCannotBeWrittenChangesNoOutcome(@TempDir Path dir) throws IOException {
        Path aFile = Files.writeString(dir.resolve("a-file"), "not a folder");

        Events events = EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.report.file", aFile.resolve("report.md").toString())
                .configurationParameter("verdict4j.results.dir", aFile.resolve("results").toString())
                .selectors(selectClass(BetterCandidate.class), selectClass(ModelCallFails.class))
                .execute().testEvents();

        events.assertStatistics(stats -> stats.started(2).succeeded(1).failed(1));
        assertInstanceOf(RunFailedException.class, failure(events));
    }

    // Recording a comparison reads the error's message. One that can't be read must not take the
    // place of the error the test failed with.
    @Test
    void anErrorThatCantBeDescribedStillFailsTheTestAsItself(@TempDir Path dir) {
        Events events = EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.report.file", "")
                .configurationParameter("verdict4j.results.dir", dir.toString())
                .configurationParameter("verdict4j.cache", "off")
                .selectors(selectClass(ErrorWithoutAMessage.class)).execute().testEvents();

        events.assertStatistics(stats -> stats.started(1).failed(1));
        assertInstanceOf(RunFailedException.class, failure(events));
        assertInstanceOf(UnreadableMessage.class, failure(events).getCause());
    }

    // --- Fixtures -------------------------------------------------------------------------------

    /** A version whose model gets the order number right at the given rate. */
    static PromptUnderTest orders(long seed, double passRate) {
        return PromptUnderTest.of("Answer briefly.", FakeModel.of(seed, request -> passRate,
                request -> "Order " + request.userMessage().replaceAll("\\D", "") + " ships today.",
                request -> "Sorry, I can't find that order."));
    }

    static class BetterCandidate {
        @Baseline
        static PromptUnderTest before() {
            return orders(1, 0.4);
        }

        @Candidate
        static PromptUnderTest after() {
            return orders(2, 0.95);
        }

        @Cases("cases/orders.jsonl")
        void answersWithTheOrderNumber(Case c, PromptUnderTest reply) {
            check(reply.run(c.input())).contains(c.expected("orderNumber"));
        }
    }

    static class WorseCandidateFailsOnWorse {
        @Baseline
        static PromptUnderTest before() {
            return orders(3, 0.95);
        }

        @Candidate
        static PromptUnderTest after() {
            return orders(4, 0.4);
        }

        @Cases(value = "cases/orders.jsonl", failOn = Verdict.WORSE)
        void answersWithTheOrderNumber(Case c, PromptUnderTest reply) {
            check(reply.run(c.input())).contains(c.expected("orderNumber"));
        }
    }

    static class WorseCandidateReportOnly {
        @Baseline
        static PromptUnderTest before() {
            return orders(3, 0.95);
        }

        @Candidate
        static PromptUnderTest after() {
            return orders(4, 0.4);
        }

        @Cases("/cases/orders.jsonl")
        void answersWithTheOrderNumber(Case c, PromptUnderTest reply) {
            check(reply.run(c.input())).contains(c.expected("orderNumber"));
        }
    }

    static class SameVersions {
        @Baseline
        static PromptUnderTest before() {
            return orders(5, 1.0);
        }

        @Candidate
        static PromptUnderTest after() {
            return orders(6, 1.0);
        }

        @Cases("cases/orders.jsonl")
        void answersWithTheOrderNumber(Case c, PromptUnderTest reply) {
            check(reply.run(c.input())).contains(c.expected("orderNumber"));
        }
    }

    static class EveryRunFails {
        @Baseline
        static PromptUnderTest before() {
            return orders(7, 0.9);
        }

        @Candidate
        static PromptUnderTest after() {
            return orders(8, 0.9);
        }

        @Cases("cases/orders.jsonl")
        void mentionsARefund(Case c, PromptUnderTest reply) {
            check(reply.run(c.input())).contains("refund");
        }
    }

    static class CountsRuns {
        static final Map<String, AtomicInteger> CALLS = new ConcurrentHashMap<>();
        static final AtomicInteger BEFORE_EACH = new AtomicInteger();

        @Baseline
        static String before() {
            return "old";
        }

        @Candidate
        static String after() {
            return "new";
        }

        @BeforeEach
        void setUp() {
            BEFORE_EACH.incrementAndGet();
        }

        @Cases(value = "cases/orders.jsonl", runs = 3)
        void counts(Case c, String version) {
            CALLS.computeIfAbsent(version + " " + c.id(), key -> new AtomicInteger()).incrementAndGet();
        }
    }

    // The method runs through reflection on verdict4j's threads here; each run's calls must still
    // be counted against that run.
    @Test
    void reportsTokensAndCostWhenRunsGoSeveralAtOnce() {
        Events events = run(PricedInParallel.class);

        String report = report(events);
        assertTrue(report.contains("\ntokens in  "), report);
        assertTrue(report.contains("\ncost       "), report);
        assertTrue(report.contains("\nspent      "), report);
        assertTrue(report.contains(" on 160 answers"), report);
    }

    // Two metrics over the same versions in one test run: the second makes no calls.
    @Test
    void twoMetricsOnTheSameVersionsShareTheirAnswers() {
        TwoMetrics.CALLS.set(0);

        Events events = run(TwoMetrics.class);

        events.assertStatistics(stats -> stats.started(2).succeeded(2));
        assertEquals(40 * 2 * 2, TwoMetrics.CALLS.get(), "40 cases, 2 runs, 2 sides, once");
        List<String> summaries = events.reportingEntryPublished().stream()
                .map(event -> event.getRequiredPayload(ReportEntry.class).getKeyValuePairs().get("verdict4j"))
                .toList();
        assertFalse(summaries.get(0).contains("cache"), summaries.get(0));
        assertTrue(summaries.get(1).contains("\ncache      all 160 answers came from the cache"), summaries.get(1));
    }

    @Test
    void theCacheCanBeTurnedOff() {
        TwoMetrics.CALLS.set(0);

        EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.cache", "off")
                .configurationParameter("verdict4j.report.file", "")
                .selectors(selectClass(TwoMetrics.class))
                .execute().testEvents().assertStatistics(stats -> stats.started(2).succeeded(2));

        assertEquals(2 * 40 * 2 * 2, TwoMetrics.CALLS.get());
    }

    @Test
    void theCacheSettingMustBeKnown() {
        Events events = withCache("file", null, TwoMetrics.class);

        events.assertStatistics(stats -> stats.started(2).failed(2));
        assertEquals("verdict4j.cache must be \"memory\", \"disk\" or \"off\", got \"file\"", failure(events).getMessage());
    }

    // The next test run, even in a new JVM, takes the answers from disk and makes no calls.
    @Test
    void aDiskCacheOutlivesTheTestRun(@TempDir Path dir) {
        NamedTwoMetrics.CALLS.set(0);

        withCache("disk", dir, NamedTwoMetrics.class).assertStatistics(stats -> stats.started(2).succeeded(2));
        Events again = withCache("disk", dir, NamedTwoMetrics.class);

        again.assertStatistics(stats -> stats.started(2).succeeded(2));
        assertEquals(40 * 2 * 2, NamedTwoMetrics.CALLS.get(), "only the first method of the first run called");
        List<String> summaries = again.reportingEntryPublished().stream()
                .map(event -> event.getRequiredPayload(ReportEntry.class).getKeyValuePairs().get("verdict4j"))
                .toList();
        summaries.forEach(summary -> assertTrue(summary.contains("\ncache      all 160 answers came from the cache"), summary));
    }

    // Without a name the model can't be known again, so its answers stay in memory, and the summary
    // says so rather than letting every run pay quietly.
    @Test
    void aDiskCacheSaysWhenAModelHasNoName(@TempDir Path dir) {
        TwoMetrics.CALLS.set(0);

        Events events = withCache("disk", dir, TwoMetrics.class);

        events.assertStatistics(stats -> stats.started(2).succeeded(2));
        assertEquals(40 * 2 * 2, TwoMetrics.CALLS.get(), "the second method still took the first one's answers");
        String first = events.reportingEntryPublished().stream()
                .map(event -> event.getRequiredPayload(ReportEntry.class).getKeyValuePairs().get("verdict4j"))
                .findFirst().orElseThrow();
        assertTrue(first.contains("\ncache      160 new answers weren't saved: ") && first.contains(" has no name"), first);
    }

    // Setting only the directory would look like a disk cache and pay on every run.
    @Test
    void aCacheDirectoryWithoutADiskCacheIsAMistake(@TempDir Path dir) {
        Events events = withCache(null, dir, TwoMetrics.class);

        events.assertStatistics(stats -> stats.started(2).failed(2));
        assertInstanceOf(ExtensionConfigurationException.class, failure(events));
        assertEquals("verdict4j.cache.dir is set, but verdict4j.cache isn't: set verdict4j.cache=disk to keep answers there",
                failure(events).getMessage());
    }

    // With the directory in junit-platform.properties, -Dverdict4j.cache=off still gives one fresh run.
    @Test
    void anExplicitSettingBesideTheDirectoryIsAChoice(@TempDir Path dir) {
        NamedTwoMetrics.CALLS.set(0);

        withCache("disk", dir, NamedTwoMetrics.class).assertStatistics(stats -> stats.started(2).succeeded(2));
        withCache("off", dir, NamedTwoMetrics.class).assertStatistics(stats -> stats.started(2).succeeded(2));
        withCache("memory", dir, NamedTwoMetrics.class).assertStatistics(stats -> stats.started(2).succeeded(2));

        assertEquals(160 + 2 * 160 + 160, NamedTwoMetrics.CALLS.get(), "off asks every time, memory once per run");
    }

    @Test
    void aCacheDirectoryThatCantBeMadeFailsBeforeAnyCall(@TempDir Path dir) throws IOException {
        TwoMetrics.CALLS.set(0);
        Path file = Files.writeString(dir.resolve("taken"), "a file");

        Events events = withCache("disk", file.resolve("cache"), TwoMetrics.class);

        events.assertStatistics(stats -> stats.started(2).failed(2));
        assertInstanceOf(ExtensionConfigurationException.class, failure(events));
        assertTrue(failure(events).getMessage().startsWith("couldn't create the cache directory "), failure(events).getMessage());
        assertEquals(0, TwoMetrics.CALLS.get());
    }

    // A @Candidate alone, compared with its prompt as it was at a git ref: the same check scores
    // the old prompt and the new one in one paired run.
    @Test
    void aCandidateAloneIsComparedWithItsPromptAtTheRef(@TempDir Path repo) throws IOException {
        repoWithPrompt(repo, "Answer.\n", FROM_GIT_PROMPT);
        FromGit.CALLS.set(0);

        Events events = withRef("HEAD", repo, FromGit.class);

        events.assertStatistics(stats -> stats.started(1).succeeded(1));
        String summary = report(events);
        assertTrue(summary.contains("\nbaseline   0.0% of runs passed\ncandidate  100.0% of runs passed\n"), summary);
        assertTrue(summary.contains("\nverdict    better"), summary);
        assertEquals(40 * 5 * 2, FromGit.CALLS.get());
    }

    // On a pull request that doesn't touch the prompt, the comparison costs nothing and can't
    // raise a false alarm.
    @Test
    void anUnchangedPromptIsSkippedWithoutACall(@TempDir Path repo) throws IOException {
        String head = repoWithPrompt(repo, FROM_GIT_PROMPT, FROM_GIT_PROMPT);
        FromGit.CALLS.set(0);

        Events events = withRef("HEAD", repo, FromGit.class);

        events.assertStatistics(stats -> stats.started(1).aborted(1).failed(0));
        assertEquals("unchanged since HEAD at " + head + " (prompts/from-git.txt), so there's nothing to compare",
                abortReason(events));
        assertEquals(0, FromGit.CALLS.get());
    }

    @Test
    void aPromptNewSinceTheRefIsSkipped(@TempDir Path repo) throws IOException {
        String head = repoWithPrompt(repo, null, FROM_GIT_PROMPT);
        FromGit.CALLS.set(0);

        Events events = withRef("HEAD", repo, FromGit.class);

        events.assertStatistics(stats -> stats.started(1).aborted(1).failed(0));
        assertEquals("prompts/from-git.txt is new since HEAD at " + head + ", so there's nothing to compare with",
                abortReason(events));
        assertEquals(0, FromGit.CALLS.get());
    }

    // Model calls cost money: a ref the clone hasn't got fails before any.
    @Test
    void aRefThatIsntThereFailsBeforeAnyCall(@TempDir Path repo) throws IOException {
        repoWithPrompt(repo, "Answer.\n", FROM_GIT_PROMPT);
        FromGit.CALLS.set(0);

        Events events = withRef("origin/main", repo, FromGit.class);

        events.assertStatistics(stats -> stats.started(1).failed(1));
        assertInstanceOf(ExtensionConfigurationException.class, failure(events));
        assertEquals("origin/main isn't in this clone. Check the name, or fetch it first, such as "
                + "git fetch --depth 1 origin main:refs/remotes/origin/main", failure(events).getMessage());
        assertEquals(0, FromGit.CALLS.get());
    }

    // A candidate built without reading a file is the same version at every ref.
    @Test
    void aCandidateThatReadsNoFileIsAMistake(@TempDir Path repo) throws IOException {
        repoWithPrompt(repo, "Answer.\n", FROM_GIT_PROMPT);

        Events events = withRef("HEAD", repo, InlineCandidate.class);

        events.assertStatistics(stats -> stats.started(1).failed(1));
        assertEquals(NO_FILE_READ, failure(events).getMessage());
    }

    // Read when the class was set up, before the candidate method ran: nothing to take from the ref.
    @Test
    void aPromptReadIntoAFieldIsAMistake(@TempDir Path repo) throws IOException {
        repoWithPrompt(repo, "Answer.\n", FROM_GIT_PROMPT);

        Events events = withRef("HEAD", repo, PromptInAField.class);

        events.assertStatistics(stats -> stats.started(1).failed(1));
        assertEquals(NO_FILE_READ, failure(events).getMessage());
    }

    // Loaded on first use, inside the candidate method: read for the candidate only, so both
    // versions would be the same prompt. Refused rather than paid for as a comparison.
    @Test
    void aPromptLoadedOnFirstUseIsRefused(@TempDir Path repo) throws IOException {
        repoWithPrompt(repo, "Answer.\n", FROM_GIT_PROMPT);
        FromGit.CALLS.set(0);

        Events events = withRef("HEAD", repo, PromptLoadedOnFirstUse.class);

        events.assertStatistics(stats -> stats.started(1).failed(1));
        assertInstanceOf(ExtensionConfigurationException.class, failure(events));
        assertTrue(failure(events).getMessage().startsWith("prompts/from-git.txt was read for only one of the two versions"),
                failure(events).getMessage());
        assertEquals(0, FromGit.CALLS.get());
    }

    private static final String NO_FILE_READ = "@Candidate method current() read no file through "
            + "PromptFile.read or PromptUnderTest.fromResource while it ran, so at HEAD it's the same version and "
            + "there's nothing to compare. Read its prompt inside the method, not into a field beforehand or when "
            + "the version is called, or add a @Baseline";

    // A framework's own object as the version, its prompt read through PromptFile while the
    // candidate is built: compared with its prompt at the ref.
    @Test
    void aFrameworksOwnObjectIsComparedWithItsPromptAtTheRef(@TempDir Path repo, @TempDir Path dir) throws IOException {
        String head = repoWithPrompt(repo, "Answer.\n", FROM_GIT_PROMPT);
        FrameworkFromGit.CALLS.set(0);

        EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.report.file", "")
                .configurationParameter("verdict4j.results.dir", dir.toString())
                .configurationParameter("verdict4j.baseline.ref", "HEAD")
                .configurationParameter("verdict4j.baseline.dir", repo.toString())
                .selectors(selectClass(FrameworkFromGit.class)).execute().testEvents()
                .assertStatistics(stats -> stats.started(1).succeeded(1));

        Results.Entry entry = Results.read(dir).get(0);
        assertEquals(Results.Outcome.COMPARED, entry.outcome());
        assertEquals(Verdict.BETTER, entry.verdict());
        assertEquals("HEAD at " + head, entry.baseline());
        assertTrue(FrameworkFromGit.CALLS.get() > 0);
    }

    @Test
    void aFrameworksOwnObjectWhosePromptDidntChangeIsSkipped(@TempDir Path repo) throws IOException {
        repoWithPrompt(repo, FROM_GIT_PROMPT, FROM_GIT_PROMPT);
        FrameworkFromGit.CALLS.set(0);

        Events events = withRef("HEAD", repo, FrameworkFromGit.class);

        events.assertStatistics(stats -> stats.started(1).aborted(1));
        assertTrue(abortReason(events).startsWith("unchanged since HEAD at "), abortReason(events));
        assertEquals(0, FrameworkFromGit.CALLS.get());
    }

    // Read each time the version is called, as LangChain4j's systemMessageProvider(id -> ...) would:
    // that's on the run's thread, with today's text for both sides.
    @Test
    void aPromptReadWhenTheVersionIsCalledIsAMistake(@TempDir Path repo) throws IOException {
        repoWithPrompt(repo, "Answer.\n", FROM_GIT_PROMPT);

        Events events = withRef("HEAD", repo, PromptReadOnEveryCall.class);

        events.assertStatistics(stats -> stats.started(1).failed(1));
        assertEquals(NO_FILE_READ, failure(events).getMessage());
    }

    // An explicit @Baseline says what to compare, so the ref isn't used, or even looked up.
    @Test
    void anExplicitBaselineIsComparedAsWritten(@TempDir Path repo) {
        TwoMetrics.CALLS.set(0);

        withRef("origin/missing", repo, TwoMetrics.class).assertStatistics(stats -> stats.started(2).succeeded(2));
    }

    private static final String FROM_GIT_PROMPT = "Answer, and repeat the order number.\n";

    /**
     * A repository whose prompts/from-git.txt is {@code committed} at HEAD (absent if null) and
     * {@code now} in the working tree, which is also the test classpath's copy. Returns HEAD's
     * short commit.
     */
    private static String repoWithPrompt(Path repo, String committed, String now) throws IOException {
        git(repo, "init", "-q");
        git(repo, "config", "core.autocrlf", "false");
        Path prompt = repo.resolve("src/test/resources/prompts/from-git.txt");
        Files.createDirectories(prompt.getParent());
        if (committed != null) {
            Files.writeString(prompt, committed);
        } else {
            Files.writeString(repo.resolve("README.md"), "A repository without the prompt.\n");
        }
        git(repo, "add", "-A");
        git(repo, "commit", "-q", "-m", "base");
        Files.writeString(prompt, now);
        return git(repo, "rev-parse", "--short=7", "HEAD").trim();
    }

    private static String git(Path dir, String... args) throws IOException {
        List<String> command = new java.util.ArrayList<>(List.of("git", "-c", "user.name=verdict4j",
                "-c", "user.email=test@example.com", "-c", "commit.gpgsign=false", "-c", "init.defaultBranch=main"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        try {
            assertEquals(0, process.waitFor(), String.join(" ", args) + ": " + output);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
        return output;
    }

    private static Events withRef(String ref, Path repo, Class<?> fixture) {
        return EngineTestKit.engine("junit-jupiter")
                .configurationParameter("verdict4j.report.file", "")
                .configurationParameter("verdict4j.baseline.ref", ref)
                .configurationParameter("verdict4j.baseline.dir", repo.toString())
                .selectors(selectClass(fixture)).execute().testEvents();
    }

    private static String abortReason(Events events) {
        return events.aborted().stream()
                .map(event -> event.getRequiredPayload(TestExecutionResult.class))
                .findFirst().orElseThrow()
                .getThrowable().orElseThrow().getMessage();
    }

    private static Events withCache(String cache, Path dir, Class<?> fixture) {
        EngineTestKit.Builder engine = EngineTestKit.engine("junit-jupiter").configurationParameter("verdict4j.report.file", "");
        if (cache != null) {
            engine = engine.configurationParameter("verdict4j.cache", cache);
        }
        if (dir != null) {
            engine = engine.configurationParameter("verdict4j.cache.dir", dir.toString());
        }
        return engine.selectors(selectClass(fixture)).execute().testEvents();
    }

    @TestMethodOrder(MethodOrderer.MethodName.class)
    static class TwoMetrics {
        static final AtomicInteger CALLS = new AtomicInteger();
        static final Model MODEL = request -> {
            CALLS.incrementAndGet();
            return ModelResponse.of("Order " + request.userMessage().replaceAll("\\D", ""), 30, 10);
        };

        @Baseline
        static PromptUnderTest before() {
            return PromptUnderTest.of("Answer.", MODEL);
        }

        @Candidate
        static PromptUnderTest after() {
            return PromptUnderTest.of("Answer briefly.", MODEL);
        }

        @Cases(value = "cases/orders.jsonl", runs = 2)
        void a_repeatsTheOrderNumber(Case c, PromptUnderTest reply) {
            reply.run(c.input());
        }

        @Cases(value = "cases/orders.jsonl", runs = 2)
        void b_staysShort(Case c, PromptUnderTest reply) {
            reply.run(c.input());
        }
    }

    static class FromGit {
        static final AtomicInteger CALLS = new AtomicInteger();
        static final Model MODEL = request -> {
            CALLS.incrementAndGet();
            return ModelResponse.of(request.systemPrompt().contains("repeat")
                    ? "Order " + request.userMessage().replaceAll("\\D", "") + " ships today." : "It ships today.");
        };

        @Candidate
        static PromptUnderTest current() {
            return PromptUnderTest.fromResource("prompts/from-git.txt", MODEL);
        }

        @Cases("cases/orders.jsonl")
        void repeatsTheOrderNumber(Case c, PromptUnderTest reply) {
            check(reply.run(c.input())).contains(c.expected("orderNumber"));
        }
    }

    // A function stands in for a framework's own object, such as a ChatClient built with the prompt.
    static class FrameworkFromGit {
        static final AtomicInteger CALLS = new AtomicInteger();

        @Candidate
        static Function<String, String> current() {
            return chatbot(PromptFile.read("prompts/from-git.txt"));
        }

        static Function<String, String> chatbot(String system) {
            return input -> {
                CALLS.incrementAndGet();
                return system.contains("repeat") ? "Order " + input.replaceAll("\\D", "") + " ships today." : "It ships today.";
            };
        }

        @Cases("cases/orders.jsonl")
        void repeatsTheOrderNumber(Case c, Function<String, String> chatbot) {
            check(chatbot.apply(c.input())).contains(c.expected("orderNumber"));
        }
    }

    static class PromptReadOnEveryCall {
        @Candidate
        static Function<String, String> current() {
            return input -> FrameworkFromGit.chatbot(PromptFile.read("prompts/from-git.txt")).apply(input);
        }

        @Cases("cases/orders.jsonl")
        void repeatsTheOrderNumber(Case c, Function<String, String> chatbot) {
            check(chatbot.apply(c.input())).contains(c.expected("orderNumber"));
        }
    }

    static class PromptInAField {
        static final PromptUnderTest CURRENT = PromptUnderTest.fromResource("prompts/from-git.txt", FromGit.MODEL);

        @Candidate
        static PromptUnderTest current() {
            return CURRENT;
        }

        @Cases("cases/orders.jsonl")
        void repeatsTheOrderNumber(Case c, PromptUnderTest reply) {
            check(reply.run(c.input())).contains(c.expected("orderNumber"));
        }
    }

    static class PromptLoadedOnFirstUse {
        // Initialized the first time current() touches it, which is while the candidate is built.
        static final class Holder {
            static final PromptUnderTest PROMPT = PromptUnderTest.fromResource("prompts/from-git.txt", FromGit.MODEL);
        }

        @Candidate
        static PromptUnderTest current() {
            return Holder.PROMPT;
        }

        @Cases("cases/orders.jsonl")
        void repeatsTheOrderNumber(Case c, PromptUnderTest reply) {
            check(reply.run(c.input())).contains(c.expected("orderNumber"));
        }
    }

    static class InlineCandidate {
        @Candidate
        static PromptUnderTest current() {
            return PromptUnderTest.of("Answer.", request -> ModelResponse.of("It ships today."));
        }

        @Cases("cases/orders.jsonl")
        void repeatsTheOrderNumber(Case c, PromptUnderTest reply) {
            check(reply.run(c.input())).contains(c.expected("orderNumber"));
        }
    }

    @TestMethodOrder(MethodOrderer.MethodName.class)
    static class NamedTwoMetrics {
        static final AtomicInteger CALLS = new AtomicInteger();
        static final Model MODEL = ((Model) request -> {
            CALLS.incrementAndGet();
            return ModelResponse.of("Order " + request.userMessage().replaceAll("\\D", ""), 30, 10);
        }).named("orders model");

        @Baseline
        static PromptUnderTest before() {
            return PromptUnderTest.of("Answer.", MODEL);
        }

        @Candidate
        static PromptUnderTest after() {
            return PromptUnderTest.of("Answer briefly.", MODEL);
        }

        @Cases(value = "cases/orders.jsonl", runs = 2)
        void a_repeatsTheOrderNumber(Case c, PromptUnderTest reply) {
            reply.run(c.input());
        }

        @Cases(value = "cases/orders.jsonl", runs = 2)
        void b_staysShort(Case c, PromptUnderTest reply) {
            reply.run(c.input());
        }
    }

    static class PricedInParallel {
        static final Model MODEL = request -> ModelResponse
                .of("Order " + request.userMessage().replaceAll("\\D", ""), request.userMessage().length(), 5);

        @Baseline
        static PromptUnderTest before() {
            return PromptUnderTest.of("Answer.", MODEL.withPrice(Price.usdPerMillionTokens(2.5, 10)));
        }

        @Candidate
        static PromptUnderTest after() {
            return PromptUnderTest.of("Answer.", MODEL.withPrice(Price.usdPerMillionTokens(0.15, 0.6)));
        }

        @Cases(value = "cases/orders.jsonl", runs = 2, concurrency = 4)
        void answers(Case c, PromptUnderTest reply) {
            reply.run(c.input());
        }
    }

    static class RunsInParallel {
        static final AtomicInteger IN_FLIGHT = new AtomicInteger();
        static final AtomicInteger MOST_AT_ONCE = new AtomicInteger();
        static final CyclicBarrier FOUR_AT_ONCE = new CyclicBarrier(4);

        @Baseline
        static String before() {
            return "old";
        }

        @Candidate
        static String after() {
            return "new";
        }

        @Cases(value = "cases/orders.jsonl", runs = 2, concurrency = 4)
        void answers(Case c, String version) throws Exception {
            MOST_AT_ONCE.accumulateAndGet(IN_FLIGHT.incrementAndGet(), Math::max);
            try {
                if (c.id().equals("order-1")) {
                    FOUR_AT_ONCE.await(10, TimeUnit.SECONDS);
                }
            } finally {
                IN_FLIGHT.decrementAndGet();
            }
        }
    }

    static class InstanceVersions {
        private final String suffix = " ships today.";

        @Baseline
        PromptUnderTest before() {
            return PromptUnderTest.of("x", FakeModel.of(9, request -> 1.0, request -> request.userMessage() + suffix,
                    request -> "no"));
        }

        @Candidate
        PromptUnderTest after() {
            return before();
        }

        @Cases("cases/orders.jsonl")
        void answers(Case c, PromptUnderTest reply) {
            check(reply.run(c.input())).contains(suffix.trim());
        }
    }

    static final class UnreadableMessage extends RuntimeException {
        private static final long serialVersionUID = 1L;

        @Override
        public String getMessage() {
            throw new IllegalStateException("this message can't be read");
        }
    }

    static class ErrorWithoutAMessage {
        @Baseline
        static PromptUnderTest before() {
            return orders(10, 0.9);
        }

        @Candidate
        static PromptUnderTest after() {
            return PromptUnderTest.of("x", request -> {
                throw new UnreadableMessage();
            });
        }

        @Cases("cases/orders.jsonl")
        void answers(Case c, PromptUnderTest reply) {
            reply.run(c.input());
        }
    }

    static class HangsOnOneCase {
        private static final java.util.concurrent.CountDownLatch NEVER = new java.util.concurrent.CountDownLatch(1);

        @Baseline
        static String before() {
            return "old";
        }

        @Candidate
        static String after() {
            return "new";
        }

        @Cases(value = "cases/orders.jsonl", runs = 1)
        void answers(Case c, String version) throws InterruptedException {
            if (version.equals("new") && c.id().equals("order-3")) {
                NEVER.await();
            }
        }
    }

    static class WholeComparisonTimesOut {
        private static final java.util.concurrent.CountDownLatch NEVER = new java.util.concurrent.CountDownLatch(1);

        @Baseline
        static String before() {
            return "old";
        }

        @Candidate
        static String after() {
            return "new";
        }

        @org.junit.jupiter.api.Timeout(1)
        @Cases(value = "cases/orders.jsonl", runs = 1, concurrency = 2)
        void answers(Case c, String version) throws InterruptedException {
            if (c.id().equals("order-3")) {
                NEVER.await();
            }
        }
    }

    static class ModelCallFails {
        @Baseline
        static PromptUnderTest before() {
            return orders(10, 0.9);
        }

        @Candidate
        static PromptUnderTest after() {
            return PromptUnderTest.of("x", request -> {
                if (request.userMessage().contains("1003")) {
                    throw new UncheckedIOException(new java.io.IOException("connection reset"));
                }
                return io.github.fobrado21.verdict4j.ModelResponse.of("Order ships today.");
            });
        }

        @Cases("cases/orders.jsonl")
        void answers(Case c, PromptUnderTest reply) {
            reply.run(c.input());
        }
    }

    static class AssumptionInBody {
        @Baseline
        static String before() {
            return "old";
        }

        @Candidate
        static String after() {
            return "new";
        }

        @Cases("cases/orders.jsonl")
        void needsAnApiKey(Case c, String version) {
            Assumptions.assumeTrue(false, "no API key");
        }
    }

    static class AssumptionInBaseline {
        @Baseline
        static String before() {
            Assumptions.assumeTrue(false, "no API key");
            return "old";
        }

        @Candidate
        static String after() {
            return "new";
        }

        @Cases("cases/orders.jsonl")
        void answers(Case c, String version) {}
    }

    static class TooFewCases {
        static final AtomicInteger CALLS = new AtomicInteger();

        @Baseline
        static String before() {
            return "old";
        }

        @Candidate
        static String after() {
            return "new";
        }

        @Cases("cases/few.jsonl")
        void answers(Case c, String version) {
            CALLS.incrementAndGet();
        }
    }

    static class MissingCaseFile {
        @Baseline
        static String before() {
            return "old";
        }

        @Candidate
        static String after() {
            return "new";
        }

        @Cases("cases/missing.jsonl")
        void answers(Case c, String version) {}
    }

    static class NoBaseline {
        @Candidate
        static String after() {
            return "new";
        }

        @Cases("cases/orders.jsonl")
        void answers(Case c, String version) {}
    }

    static class TwoBaselines {
        @Baseline
        static String before() {
            return "old";
        }

        @Baseline
        static String alsoBefore() {
            return "older";
        }

        @Candidate
        static String after() {
            return "new";
        }

        @Cases("cases/orders.jsonl")
        void answers(Case c, String version) {}
    }

    static class WrongVersionType {
        @Baseline
        static PromptUnderTest before() {
            return orders(11, 0.5);
        }

        @Candidate
        static PromptUnderTest after() {
            return orders(12, 0.5);
        }

        @Cases("cases/orders.jsonl")
        void answers(Case c, String version) {}
    }

    static class WrongParameters {
        @Baseline
        static String before() {
            return "old";
        }

        @Candidate
        static String after() {
            return "new";
        }

        @Cases("cases/orders.jsonl")
        void answers(String input) {}
    }

    // --- Helpers --------------------------------------------------------------------------------

    // The test's own events: started, finished, and any report entries it published.
    private static Events run(Class<?> fixture) {
        return EngineTestKit.engine("junit-jupiter").selectors(selectClass(fixture)).execute().testEvents();
    }

    private static Throwable failure(Events events) {
        return events.failed().stream()
                .map(event -> event.getRequiredPayload(TestExecutionResult.class))
                .findFirst().orElseThrow()
                .getThrowable().orElseThrow();
    }

    private static String configurationProblem(Class<?> fixture) {
        Events events = run(fixture);
        events.assertStatistics(stats -> stats.started(1).failed(1));
        Throwable failure = failure(events);
        assertInstanceOf(ExtensionConfigurationException.class, failure);
        return failure.getMessage();
    }

    private static String report(Events events) {
        List<String> entries = events.reportingEntryPublished().stream()
                .map(event -> event.getRequiredPayload(ReportEntry.class).getKeyValuePairs().get("verdict4j"))
                .toList();
        assertEquals(1, entries.size(), "one report entry per comparison");
        return entries.get(0);
    }
}

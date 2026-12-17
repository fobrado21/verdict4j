package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.fobrado21.verdict4j.ResponseCache.Key;
import io.github.fobrado21.verdict4j.ResponseCache.Recorded;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The response cache on disk: a later run, in a new cache over the same directory, replays exactly
 * what was recorded and pays only for what's missing; nothing on disk can stop or skew a comparison.
 */
class DiskCacheTest {

    private static final List<Case> CASES = IntStream.range(0, 20)
            .mapToObj(i -> Case.of("c-" + i, "order " + (4100 + i), Map.of()))
            .toList();
    private static final int RUNS = 2;
    private static final int ALL_CALLS = CASES.size() * RUNS * 2;
    private static final long MONDAY = Instant.parse("2026-12-14T09:30:00Z").toEpochMilli();
    private static final long TUESDAY = Instant.parse("2026-12-15T16:00:00Z").toEpochMilli();
    private static final String JVM_SESSION = ResponseCache.session;
    /** Monday's date where the tests run: the summary gives the day in the machine's time zone. */
    private static final String MONDAY_HERE = Instant.ofEpochMilli(MONDAY).atZone(ZoneId.systemDefault()).toLocalDate().toString();

    @TempDir
    Path directory;

    private final AtomicLong now = new AtomicLong();

    @BeforeEach
    void pinTheClocks() {
        RunMeter.clock = now::get;
        ResponseCache.wallClock = () -> MONDAY;
    }

    @AfterEach
    void restoreTheClocks() {
        RunMeter.clock = System::nanoTime;
        ResponseCache.wallClock = System::currentTimeMillis;
        ResponseCache.session = JVM_SESSION;
    }

    /**
     * Answers with a new number on every call, so two calls never look alike by accident. Each call
     * takes 10 ms on the pinned clock, plus 1 ms per call before it, so every latency is different.
     */
    private final class Counting implements Model {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public ModelResponse generate(ModelRequest request) {
            int call = calls.incrementAndGet();
            now.addAndGet((10 + call) * 1_000_000L);
            return ModelResponse.of(request.userMessage() + " #" + call, 100 + call, 10 + call % 7);
        }
    }

    private Experiment onDisk() {
        return Experiment.of(CASES).withRuns(RUNS).withCache(ResponseCache.onDisk(directory));
    }

    private static ExperimentResult compare(Experiment experiment, Model before, Model after) {
        return experiment.compare(PromptUnderTest.of("old", before), PromptUnderTest.of("new", after),
                (c, version) -> Checks.check(version.run(c.input())).containsPattern("[02468]$"));
    }

    private List<Path> answerFiles() throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.filter(file -> file.getFileName().toString().endsWith(".json")).sorted().toList();
        }
    }

    // The point of a disk cache: run it again tomorrow, from a new JVM, and pay for nothing, with
    // exactly the result that was recorded.
    @Test
    void aLaterRunReplaysExactlyWhatWasRecordedWithoutACall() {
        Counting counting = new Counting();
        Model model = counting.named("counting v1").withPrice(Price.usdPerMillionTokens(1, 2));

        ResponseCache.session = "monday";
        ExperimentResult recorded = compare(onDisk(), model, model);
        ResponseCache.session = "tuesday";
        ResponseCache.wallClock = () -> TUESDAY;
        ExperimentResult replayed = compare(onDisk(), model, model);

        assertEquals(ALL_CALLS, counting.calls.get());
        assertEquals(recorded.comparison(), replayed.comparison());
        for (int i = 0; i < CASES.size(); i++) {
            assertEquals(recorded.cases().get(i).baselineFailures(), replayed.cases().get(i).baselineFailures());
            assertEquals(recorded.cases().get(i).candidateFailures(), replayed.cases().get(i).candidateFailures());
        }
        assertEquals(recorded.latencySeconds(), replayed.latencySeconds(), "every answer from one session");
        assertEquals(recorded.inputTokens(), replayed.inputTokens());
        assertEquals(recorded.outputTokens(), replayed.outputTokens());
        assertEquals(recorded.costUsd(), replayed.costUsd());
        assertEquals("all 80 answers came from the cache, the oldest from " + MONDAY_HERE, line(replayed, "cache"));
        assertFalse(replayed.summary().contains("spent"), replayed.summary());
    }

    // The usual way it's used: the baseline stays, the candidate changes. The baseline's answers are
    // replayed; its times, from another day, can't be set against today's.
    @Test
    void aKeptBaselineWithANewCandidateComparesEverythingButLatency() {
        Counting counting = new Counting();
        Model model = counting.named("counting v1").withPrice(Price.usdPerMillionTokens(1, 2));
        ResponseCache.session = "monday";
        compare(onDisk(), model, model);

        ResponseCache.session = "tuesday";
        ResponseCache.wallClock = () -> TUESDAY;
        ExperimentResult result = onDisk().compare(PromptUnderTest.of("old", model), PromptUnderTest.of("newer", model),
                (c, version) -> version.run(c.input()));

        assertEquals(ALL_CALLS + CASES.size() * RUNS, counting.calls.get(), "only the new candidate was asked");
        assertTrue(result.latencySeconds().isEmpty());
        assertTrue(result.summary().contains("\nlatency    not measured: 40 of 80 runs replayed answers from an earlier"
                + " session, and times from different sessions can't be compared"), result.summary());
        assertTrue(result.inputTokens().isPresent());
        assertTrue(result.costUsd().isPresent());
        assertEquals("40 of 80 answers came from the cache, the oldest from " + MONDAY_HERE, line(result, "cache"));
    }

    // Within one session a replay is as fair as in memory: same machine, same hour.
    @Test
    void answersFromTheSameSessionStillCompareLatency() {
        Counting counting = new Counting();
        Model model = counting.named("counting v1");
        compare(onDisk(), model, model);

        ExperimentResult result = onDisk().compare(PromptUnderTest.of("old", model), PromptUnderTest.of("newer", model),
                (c, version) -> version.run(c.input()));

        assertTrue(result.latencySeconds().isPresent());
        assertEquals("40 of 80 answers came from the cache", line(result, "cache"));
    }

    // Below 1 ms an answer is in-process code and latency is never shown, so neither is why it wasn't.
    @Test
    void belowAMillisecondNoLatencyLineAppearsEither() {
        Model instant = ((Model) request -> ModelResponse.of(request.userMessage())).named("instant");
        ResponseCache.session = "monday";
        compare(onDisk(), instant, instant);

        ResponseCache.session = "tuesday";
        ExperimentResult result = onDisk().compare(PromptUnderTest.of("old", instant), PromptUnderTest.of("newer", instant),
                (c, version) -> version.run(c.input()));

        assertEquals("", line(result, "latency"), result.summary());
        assertEquals("40 of 80 answers came from the cache, the oldest from " + MONDAY_HERE, line(result, "cache"));
    }

    // Nothing in a model says what it is, so without a name it can't be found again. It's still
    // kept in memory for this run, and the summary says it wasn't saved.
    @Test
    void anUnnamedModelIsKeptOnlyInMemoryAndTheSummarySaysSo() throws IOException {
        Counting counting = new Counting();
        ResponseCache cache = ResponseCache.onDisk(directory);
        Experiment experiment = Experiment.of(CASES).withRuns(RUNS).withCache(cache);

        ExperimentResult first = compare(experiment, counting, counting);
        ExperimentResult again = compare(experiment, counting, counting);
        compare(onDisk(), counting, counting);

        assertEquals(2 * ALL_CALLS, counting.calls.get(), "the same cache replayed; a new one couldn't");
        assertEquals(List.of(), answerFiles());
        assertEquals("80 new answers weren't saved: " + counting
                + " has no name, so the cache can't know it again: give it one with Model.named", line(first, "cache"));
        assertEquals("all 80 answers came from the cache", line(again, "cache"));
    }

    // On disk the name is the model: another instance with the same name is the same model, and a
    // new name is a new model, even on the same instance.
    @Test
    void theNameIsWhatTellsModelsApartOnDisk() {
        Counting first = new Counting();
        Counting second = new Counting();

        compare(onDisk(), first.named("v1"), first.named("v1"));
        compare(onDisk(), second.named("v1"), second.named("v1"));
        compare(onDisk(), first.named("v2"), first.named("v2"));

        assertEquals(2 * ALL_CALLS, first.calls.get());
        assertEquals(0, second.calls.get());
    }

    @Test
    void theLastNameGivenWins() {
        Counting counting = new Counting();
        compare(onDisk(), counting.named("v1"), counting.named("v1"));

        compare(onDisk(), counting.named("v2").named("v1"), counting.named("v2").named("v1"));
        assertEquals(ALL_CALLS, counting.calls.get());
        compare(onDisk(), counting.named("v1").named("v2"), counting.named("v1").named("v2"));
        assertEquals(2 * ALL_CALLS, counting.calls.get());
    }

    // The answer is kept before any price, whichever order the name and the price were given in,
    // so a new price needs no call and shows the new cost.
    @Test
    void aNewPriceNeedsNoNewCallsInEitherOrder() throws IOException {
        Counting counting = new Counting();
        Price cheap = Price.usdPerMillionTokens(1, 1);
        Price dear = Price.usdPerMillionTokens(10, 10);

        ExperimentResult first = compare(onDisk(), counting.withPrice(cheap).named("m"), counting.withPrice(cheap).named("m"));
        ExperimentResult second = compare(onDisk(), counting.named("m").withPrice(dear), counting.named("m").withPrice(dear));
        ExperimentResult third = compare(onDisk(), counting.withPrice(cheap).named("m").withPrice(dear),
                counting.withPrice(cheap).named("m").withPrice(dear));

        assertEquals(ALL_CALLS, counting.calls.get());
        assertEquals(10 * first.costUsd().orElseThrow().baseline(), second.costUsd().orElseThrow().baseline(), 1e-15);
        assertEquals(second.costUsd(), third.costUsd(), "the price given last wins");
        for (Path file : answerFiles()) {
            assertFalse(Files.readString(file).contains("costUsd"), "a price is never kept: " + file);
        }
    }

    // A cost the provider reported itself is part of the answer, so it's kept.
    @Test
    void aCostTheProviderReportedIsKept() {
        AtomicInteger calls = new AtomicInteger();
        Model reportsCost = request -> {
            calls.incrementAndGet();
            return ModelResponse.of("answer", 100, 10).withCostUsd(0.00042);
        };
        Model named = reportsCost.named("reports cost");

        ExperimentResult first = compare(onDisk(), named, named);
        ExperimentResult replayed = compare(onDisk(), named, named);

        assertEquals(ALL_CALLS, calls.get());
        assertEquals(0.00042, replayed.costUsd().orElseThrow().baseline(), 1e-18);
        assertEquals(first.costUsd(), replayed.costUsd());
    }

    // Unknown counts and costs are never 0, on disk either.
    @Test
    void anAnswerWithoutCountsComesBackWithoutThem() {
        Model plain = (request -> ModelResponse.of("answer"));
        Model named = plain.named("plain");

        compare(onDisk(), named, named);
        ExperimentResult replayed = compare(onDisk(), named, named);

        assertTrue(replayed.inputTokens().isEmpty());
        assertTrue(replayed.costUsd().isEmpty());
    }

    // An A/A comparison must keep its noise on disk too: the sides never share an answer, and each
    // side's files start with its name.
    @Test
    void theSidesStayApartOnDisk() throws IOException {
        Counting counting = new Counting();
        Model same = counting.named("same");
        List<String> baseline = Collections.synchronizedList(new ArrayList<>());
        List<String> candidate = Collections.synchronizedList(new ArrayList<>());

        onDisk().compare(PromptUnderTest.of("old", same), PromptUnderTest.of("old", same), (c, version) -> {
            String answer = version.run(c.input());
            (RunMeter.current().side().equals("baseline") ? baseline : candidate).add(answer);
        });
        onDisk().compare(PromptUnderTest.of("old", same), PromptUnderTest.of("old", same), (c, version) -> {
            String answer = version.run(c.input());
            (RunMeter.current().side().equals("baseline") ? baseline : candidate).add(answer);
        });

        assertEquals(ALL_CALLS, counting.calls.get(), "the second A/A run replayed the first");
        assertEquals(baseline.subList(0, ALL_CALLS / 2).stream().sorted().toList(),
                baseline.subList(ALL_CALLS / 2, ALL_CALLS).stream().sorted().toList());
        assertTrue(Collections.disjoint(baseline, candidate));
        List<String> names = answerFiles().stream().map(file -> file.getFileName().toString()).toList();
        assertEquals(ALL_CALLS, names.size());
        assertEquals(ALL_CALLS / 2, names.stream().filter(name -> name.matches("baseline-[0-9a-f]{64}\\.json")).count());
        assertEquals(ALL_CALLS / 2, names.stream().filter(name -> name.matches("candidate-[0-9a-f]{64}\\.json")).count());
    }

    // What a disk cache is for: a call fails for good halfway, and the rerun pays only for the rest.
    @Test
    void aRerunAfterAFailedCallPaysOnlyForWhatWasntAsked() {
        Counting counting = new Counting();
        AtomicInteger asked = new AtomicInteger();
        Model failsOnce = request -> {
            if (asked.incrementAndGet() == 31) {
                throw new IllegalStateException("the provider gave up");
            }
            return counting.generate(request);
        };
        Model model = failsOnce.named("m").withPrice(Price.usdPerMillionTokens(1, 1));

        assertThrows(RunFailedException.class, () -> compare(onDisk(), model, model));
        ExperimentResult rerun = compare(onDisk(), model, model);

        assertEquals(ALL_CALLS, counting.calls.get(), "30 answers before the failure, then the other 50");
        assertTrue(line(rerun, "spent").endsWith(" on 50 answers"), rerun.summary());
        assertEquals("30 of 80 answers came from the cache", line(rerun, "cache"));
    }

    @Test
    void runsBeyondTheKeptOnesAreNewCalls() {
        Counting counting = new Counting();
        Model model = counting.named("m");

        compare(onDisk(), model, model);
        compare(Experiment.of(CASES).withRuns(5).withCache(ResponseCache.onDisk(directory)), model, model);

        assertEquals(CASES.size() * 5 * 2, counting.calls.get());
    }

    // A file torn by hand or by a merge, edited, from another format, or gone: each is a miss, and
    // the new answer replaces it. None stops the comparison.
    @Test
    void aFileThatDoesntReadIsAMissAndIsReplaced() throws IOException {
        Counting counting = new Counting();
        Model model = counting.named("m");
        compare(onDisk(), model, model);
        List<Path> files = answerFiles();
        String whole = Files.readString(files.get(0));
        Files.writeString(files.get(0), whole.substring(0, whole.length() / 2));
        Files.write(files.get(1), new byte[] {'{', (byte) 0xC3, '}'});
        Files.writeString(files.get(2), Files.readString(files.get(2)).replace("\"model\": \"m\"", "\"model\": \"n\""));
        Files.writeString(files.get(3), Files.readString(files.get(3)).replace("\"format\": 1", "\"format\": 2"));
        Files.writeString(files.get(4), Files.readString(files.get(4)).replace("\"inputTokens\": ", "\"inputTokens\": -"));
        Files.writeString(files.get(5), Files.readString(files.get(5)).replace("\"text\": ", "\"text\": 1, \"other\": "));
        Files.delete(files.get(6));

        ExperimentResult repaired = compare(onDisk(), model, model);
        compare(onDisk(), model, model);

        assertEquals(ALL_CALLS + 7, counting.calls.get());
        assertEquals("73 of 80 answers came from the cache", line(repaired, "cache"));
    }

    @Test
    void aSaveThatFailsDoesntStopTheComparisonAndTheSummarySaysSo() throws IOException {
        Counting counting = new Counting();
        Model model = counting.named("m");
        ResponseCache cache = ResponseCache.onDisk(directory.resolve("cache"));
        Files.delete(directory.resolve("cache").resolve(".gitignore"));
        Files.delete(directory.resolve("cache"));
        Files.writeString(directory.resolve("cache"), "not a directory");

        ExperimentResult result = compare(Experiment.of(CASES).withRuns(RUNS).withCache(cache), model, model);

        assertEquals(ALL_CALLS, counting.calls.get());
        assertTrue(line(result, "cache").startsWith("80 new answers weren't saved: java.nio.file."), result.summary());
        String report = MarkdownReport.render(Map.of("T.m", result));
        assertTrue(report.contains("\n> **Not saved:** 80 new answers weren't saved: `java.nio.file."), report);
    }

    @Test
    void aDirectoryThatCantBeMadeFailsBeforeAnyCall() throws IOException {
        Path file = Files.writeString(directory.resolve("taken"), "a file");

        UncheckedIOException e = assertThrows(UncheckedIOException.class, () -> ResponseCache.onDisk(file.resolve("cache")));
        assertTrue(e.getMessage().startsWith("couldn't create the cache directory "), e.getMessage());
    }

    // It holds prompts and answers, so git leaves a new directory out until someone decides otherwise.
    @Test
    void aNewDirectoryGetsAGitignoreAndAnExistingOneIsLeftAlone() throws IOException {
        Path fresh = directory.resolve("fresh");
        ResponseCache.onDisk(fresh);
        Path existing = Files.createDirectory(directory.resolve("existing"));
        ResponseCache.onDisk(existing);

        assertTrue(Files.readString(fresh.resolve(".gitignore")).endsWith("\n*\n"));
        assertFalse(Files.exists(existing.resolve(".gitignore")));
    }

    // Two JVMs sharing a directory, played here by two caches over it, both asking at once: every
    // file still reads, and a third cache replays all of them.
    @Test
    void twoCachesOnOneDirectoryAtOnceLeaveOnlyWholeFiles() throws IOException {
        Counting counting = new Counting();
        Model model = counting.named("m");
        RunMeter.clock = System::nanoTime;
        List<ExperimentResult> results = Collections.synchronizedList(new ArrayList<>());
        Runnable one = () -> results.add(compare(onDisk().withConcurrency(4), model, model));

        CompletableFuture.allOf(CompletableFuture.runAsync(one), CompletableFuture.runAsync(one)).join();
        int calls = counting.calls.get();
        compare(onDisk(), model, model);

        assertTrue(calls >= ALL_CALLS && calls <= 2 * ALL_CALLS, "calls: " + calls);
        assertEquals(calls, counting.calls.get(), "the third cache replayed everything");
        results.forEach(result -> assertFalse(result.summary().contains("saved"), result.summary()));
        for (Path file : answerFiles()) {
            String text = Files.readString(file);
            assertTrue(text.startsWith("{\n") && text.endsWith("\n}\n"), file.toString());
        }
    }

    // Anything a model can say, and anything a case can hold, comes back exactly: control
    // characters, quotes, lone surrogates, which raw UTF-8 would turn into '?'.
    @Test
    void anyTextComesBackExactly() throws IOException {
        Random random = new Random(7);
        CacheFiles files = new CacheFiles(directory);
        for (int i = 0; i < 20_000; i++) {
            Key key = new Key(text(random), random.nextBoolean() ? "baseline" : "candidate", text(random),
                    random.nextInt(10) + 1, text(random), text(random), random.nextInt(3));
            ModelResponse response = switch (random.nextInt(3)) {
                case 0 -> ModelResponse.of(text(random));
                case 1 -> ModelResponse.of(text(random), random.nextInt(100_000), random.nextInt(100_000));
                default -> ModelResponse.of(text(random), random.nextInt(100_000), random.nextInt(100_000))
                        .withCostUsd(random.nextDouble() / 1000);
            };
            Recorded recorded = new Recorded(response, Math.abs(random.nextLong()), 1_000L * random.nextInt(Integer.MAX_VALUE),
                    text(random));

            assertEquals(recorded, CacheFiles.parse(CacheFiles.entry(key, recorded), key), "entry " + i);
            if (i % 50 == 0) {
                files.write(key, recorded);
                assertEquals(recorded, files.read(key).orElseThrow(), "file " + i);
            }
        }
    }

    // A key is one JSON object, every part quoted, so moving a boundary makes another key.
    @Test
    void keysThatJoinToTheSameTextStayApart() {
        Key one = new Key("m", "baseline", "c", 1, "ab", "c", 0);
        Key other = new Key("m", "baseline", "c", 1, "a", "bc", 0);
        Key quoted = new Key("m", "baseline", "c", 1, "a\",\"user\":\"b", "c", 0);

        CacheFiles files = new CacheFiles(directory);
        assertNotEquals(files.file(one), files.file(other));
        assertNotEquals(files.file(one), files.file(quoted));
        assertNotEquals(files.file(other), files.file(quoted));
    }

    // A file whose name matches but whose key doesn't, as a hash collision or a copy would give, is a miss.
    @Test
    void aFileOnlyAnswersForTheKeyInsideIt() throws IOException {
        CacheFiles files = new CacheFiles(directory);
        Key key = new Key("m", "baseline", "c", 1, "s", "u", 0);
        Key other = new Key("m", "baseline", "c", 2, "s", "u", 0);
        files.write(other, new Recorded(ModelResponse.of("answer"), 5, 0, "s1"));
        Files.copy(files.file(other), files.file(key));

        assertTrue(files.read(key).isEmpty());
        assertNotNull(CacheFiles.parse(Files.readString(files.file(other)), other));
        assertNull(CacheFiles.parse(Files.readString(files.file(other)), key));
    }

    @Test
    void aNameCantBeBlank() {
        Model model = request -> ModelResponse.of("a");

        assertThrows(IllegalArgumentException.class, () -> model.named(" "));
        assertThrows(NullPointerException.class, () -> model.named(null));
        assertThrows(NullPointerException.class, () -> ResponseCache.onDisk(null));
        assertEquals("gpt-x, temperature 1", model.named("gpt-x, temperature 1").toString());
        assertEquals("a", model.named("n").generate(ModelRequest.of("", "q")).text());
    }

    private static String text(Random random) {
        String alphabet = "ab \"\\/\n\r\t\b\f\u0000\u001f\u007f é€😀";
        StringBuilder text = new StringBuilder();
        int length = random.nextInt(30);
        for (int i = 0; i < length; i++) {
            int pick = random.nextInt(alphabet.length() + 3);
            if (pick == alphabet.length()) {
                text.append('\uD800');
            } else if (pick == alphabet.length() + 1) {
                text.append('\uDFFF');
            } else if (pick == alphabet.length() + 2) {
                text.append((char) random.nextInt(0x10000));
            } else {
                text.append(alphabet.charAt(pick));
            }
        }
        return text.toString();
    }

    /** The summary's line for {@code name}, without its label. */
    private static String line(ExperimentResult result, String name) {
        return result.summary().lines().filter(line -> line.startsWith(String.format("%-10s ", name)))
                .map(line -> line.substring(11)).findFirst().orElse("");
    }
}

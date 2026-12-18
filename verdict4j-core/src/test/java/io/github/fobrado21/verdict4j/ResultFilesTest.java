package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.fobrado21.verdict4j.internal.Results;
import io.github.fobrado21.verdict4j.internal.Results.Entry;
import io.github.fobrado21.verdict4j.internal.Results.Outcome;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResultFilesTest {

    private static final List<Case> CASES = IntStream.range(0, 20)
            .mapToObj(i -> Case.of("c-" + i, "input " + i, Map.of("n", String.valueOf(i))))
            .toList();

    // Odd text for every string field: quotes, backslashes, control characters, a lone surrogate,
    // an emoji, backticks and pipes.
    private static final String ODD = "say \"hi\" \\ back\nnext\tline \u0000 \u001f \uD800 lone 😀 ```code``` a|b";

    @TempDir
    Path dir;

    static final class Orders {}

    static final class Elsewhere {
        static final class Orders {}
    }

    @Test
    void aComparisonComesBackExactly() throws IOException {
        Entry written = Results.compared(Orders.class, "answers", better(), "origin/main at 6f763d6");

        Results.write(dir, written);

        assertEquals(List.of(written), Results.read(dir));
    }

    @Test
    void aScoredComparisonComesBackExactly() throws IOException {
        ExperimentResult scored = Experiment.of(CASES).withRuns(2)
                .compareScores("old", "new", (c, version) -> version.equals("new") ? 4.25 : 3.0);
        Entry written = Results.compared(Orders.class, "scores", scored, null);

        Results.write(dir, written);

        assertEquals(List.of(written), Results.read(dir));
        assertTrue(Results.read(dir).get(0).scored());
    }

    @Test
    void skippedAndStoppedComparisonsComeBackWithTheirReasons() throws IOException {
        Entry skipped = Results.skipped(Orders.class, "skipped", "unchanged since origin/main at 6f763d6", null);
        Entry stopped = Results.stopped(Orders.class, "stopped", "run 3 of case c-1 failed", "origin/main at 6f763d6");

        Results.write(dir, skipped);
        Results.write(dir, stopped);

        assertEquals(List.of(skipped, stopped), Results.read(dir));
    }

    @Test
    void anyTextComesBackExactly() throws IOException {
        Comparison comparison = better().comparison();
        Entry odd = new Entry("a." + ODD, ODD, "m", Outcome.COMPARED, ODD, null, false, 3, comparison, ODD);
        Entry stopped = Results.stopped(Orders.class, "odd", ODD, ODD);

        Files.writeString(dir.resolve("odd.json"), ResultFiles.json(odd));
        Results.write(dir, stopped);

        assertEquals(List.of(odd, stopped), Results.read(dir).stream()
                .sorted((x, y) -> x.method().compareTo(y.method())).toList());
    }

    @Test
    void theFileHasOneFieldPerLine() {
        String json = ResultFiles.json(Results.skipped(Orders.class, "skipped", "why", null));

        assertEquals("""
                {
                  "format": 1,
                  "class": "io.github.fobrado21.verdict4j.ResultFilesTest$Orders",
                  "simpleName": "Orders",
                  "method": "skipped",
                  "outcome": "skipped",
                  "reason": "why"
                }
                """, json);
    }

    @Test
    void eachComparisonHasItsOwnFile() throws IOException {
        Results.write(dir, Results.skipped(Orders.class, "answers", "why", null));
        Results.write(dir, Results.skipped(Orders.class, "other", "why", null));
        Results.write(dir, Results.skipped(Elsewhere.Orders.class, "answers", "why", null));

        List<String> names = names();
        assertEquals(3, names.size(), names.toString());
        assertEquals(2, names.stream().filter(name -> name.startsWith("Orders.answers-")).count(), names.toString());
        assertEquals(3, Results.read(dir).size());
    }

    // On Windows and macOS, file names that differ only in case are one file.
    @Test
    void namesDifferWhereOnlyTheCaseOfAClassDiffers() {
        Entry upper = new Entry("a.Orders", "Orders", "m", Outcome.SKIPPED, null, "why", false, 0, null, null);
        Entry lower = new Entry("a.orders", "orders", "m", Outcome.SKIPPED, null, "why", false, 0, null, null);

        assertNotEquals(ResultFiles.fileName(upper).toLowerCase(Locale.ROOT),
                ResultFiles.fileName(lower).toLowerCase(Locale.ROOT));
    }

    @Test
    void writingAgainReplacesTheComparisonsFile() throws IOException {
        Results.write(dir, Results.stopped(Orders.class, "answers", "first try", null));
        Entry compared = Results.compared(Orders.class, "answers", better(), null);

        Results.write(dir, compared);

        assertEquals(List.of(compared), Results.read(dir));
    }

    @Test
    void aMissingDirectoryHasNoResults() throws IOException {
        assertEquals(List.of(), Results.read(dir.resolve("not-there")));
    }

    // A write in progress, the plugin's marker, a .gitignore: none of them is a result.
    @Test
    void onlyWholeJsonFilesCount() throws IOException {
        Results.write(dir, Results.skipped(Orders.class, "answers", "why", null));
        Files.writeString(dir.resolve("Orders.answers-0123.json.4567.tmp"), "{");
        Files.writeString(dir.resolve(".prepared"), "");
        Files.writeString(dir.resolve(".gitignore"), "*");
        Files.createDirectories(dir.resolve("inner.json"));

        assertEquals(1, Results.read(dir).size());
    }

    // A cache file that doesn't read is a miss; a results file left out could be a comparison that
    // got worse, passing the build. So it stops the read, naming the file.
    @Test
    void aFileThatDoesntReadStopsTheRead() throws IOException {
        Files.writeString(dir.resolve("broken.json"), "{\"format\": 1,");

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> Results.read(dir));

        assertTrue(e.getMessage().startsWith("couldn't read the results file " + dir.resolve("broken.json") + ": "),
                e.getMessage());
    }

    @Test
    void aFileThatIsntUtf8StopsTheRead() throws IOException {
        Files.write(dir.resolve("latin1.json"), "{\"reason\": \"café\"}".getBytes(StandardCharsets.ISO_8859_1));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> Results.read(dir));

        assertTrue(e.getMessage().endsWith("latin1.json: it isn't UTF-8"), e.getMessage());
    }

    @Test
    void aLaterFormatSaysToUseOneVersion() throws IOException {
        write(json().replace("\"format\": 1", "\"format\": 2"));

        assertError("it was written by a later verdict4j, in format 2 where this one reads 1: use the same verdict4j "
                + "version for the build plugin as for the tests");
    }

    @Test
    void aFormatNoVerdict4jWroteIsRefused() throws IOException {
        write(json().replace("\"format\": 1", "\"format\": 0"));

        assertError("format 0 isn't one any verdict4j wrote");
    }

    @Test
    void aMissingOrMistypedFieldIsNamed() throws IOException {
        write(json().replace("  \"method\": \"answers\",\n", ""));
        assertError("it has no \"method\"");

        write(json().replace("\"runs\": 3", "\"runs\": \"3\""));
        assertError("\"runs\" isn't a number");

        write(json().replace("\"scored\": false", "\"scored\": 0"));
        assertError("\"scored\" isn't true or false");

        write(json().replace("\"outcome\": \"compared\"", "\"outcome\": \"won\""));
        assertError("\"outcome\" is \"won\"");

        write(json().replace("\"verdict\": \"BETTER\"", "\"verdict\": \"GREAT\""));
        assertError("\"verdict\" is \"GREAT\"");
    }

    @Test
    void aVerdictItsIntervalDoesntGiveIsRefused() throws IOException {
        write(json().replace("\"verdict\": \"BETTER\"", "\"verdict\": \"WORSE\""));

        assertError("its verdict, WORSE, isn't what its interval says");
    }

    @Test
    void aRepeatedKeyIsRefused() throws IOException {
        write(json().replace("\"runs\": 3", "\"runs\": 3,\n  \"runs\": 4"));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> Results.read(dir));
        assertTrue(e.getMessage().startsWith("couldn't read the results file "), e.getMessage());
    }

    // A later verdict4j may add fields within the same format.
    @Test
    void unknownFieldsAreIgnored() throws IOException {
        Entry entry = Results.compared(Orders.class, "answers", better(), null);
        write(ResultFiles.json(entry).replace("\"format\": 1,", "\"format\": 1,\n  \"later\": {\"x\": [1, 2]},"));

        assertEquals(List.of(entry), Results.read(dir));
    }

    private String json() {
        return ResultFiles.json(Results.compared(Orders.class, "answers", better(), null));
    }

    private void write(String json) throws IOException {
        Files.writeString(dir.resolve("entry.json"), json);
    }

    private void assertError(String problem) {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> Results.read(dir));
        assertEquals("couldn't read the results file " + dir.resolve("entry.json") + ": " + problem, e.getMessage());
    }

    private List<String> names() throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    static ExperimentResult better() {
        return Experiment.of(CASES).withRuns(3).compare("old", "new", (c, version) -> {
            if (version.equals("old") && Integer.parseInt(c.expected("n")) % 2 == 1) {
                throw new AssertionError("odd cases fail on the old version");
            }
        });
    }
}

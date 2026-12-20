package io.github.fobrado21.verdict4j;

import io.github.fobrado21.verdict4j.JsonValue.JsonBoolean;
import io.github.fobrado21.verdict4j.JsonValue.JsonNumber;
import io.github.fobrado21.verdict4j.JsonValue.JsonObject;
import io.github.fobrado21.verdict4j.JsonValue.JsonString;
import io.github.fobrado21.verdict4j.internal.Results;
import io.github.fobrado21.verdict4j.internal.Results.Entry;
import io.github.fobrado21.verdict4j.internal.Results.Outcome;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The results files of {@link Results}: one JSON object per comparison, one field per line, named by
 * the test's simple name and method with a hash of the full names, so classes that share a simple
 * name, or differ only in case on a file system that ignores it, never share a file.
 *
 * <p>Read strictly, unlike the cache's files: a cache file that doesn't read is a miss and costs a
 * call, but a results file left out could be a comparison that got worse, passing the build.
 * Unknown fields are allowed, so a later verdict4j can add some without a new format.
 */
final class ResultFiles implements Results.Access {

    /** Raised only for a change older readers would misread. */
    static final int FORMAT = 1;

    static {
        Results.register(new ResultFiles());
    }

    private ResultFiles() {}

    @Override
    public Entry compared(String className, String simpleName, String method, ExperimentResult result, String baseline) {
        return new Entry(className, simpleName, method, Outcome.COMPARED, baseline, null, result.scored(),
                result.runs(), result.comparison(), MarkdownReport.section(result));
    }

    @Override
    public void write(Path directory, Entry entry) throws IOException {
        Files.createDirectories(directory);
        AtomicFiles.write(directory.resolve(Results.fileName(entry)), json(entry));
    }

    @Override
    public List<Entry> read(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        List<Path> files;
        try (Stream<Path> listed = Files.list(directory)) {
            // Temporary files of a write in progress end in .tmp, so they never count.
            files = listed.filter(file -> file.getFileName().toString().endsWith(".json") && Files.isRegularFile(file))
                    .sorted().toList();
        }
        List<Entry> entries = new ArrayList<>();
        for (Path file : files) {
            String text;
            try {
                text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(Files.readAllBytes(file))).toString();
            } catch (CharacterCodingException e) {
                throw new IllegalStateException("couldn't read the results file " + file + ": it isn't UTF-8", e);
            }
            try {
                entries.add(parse(text));
            } catch (IllegalStateException | IllegalArgumentException | JsonException e) {
                throw new IllegalStateException("couldn't read the results file " + file + ": " + e.getMessage(), e);
            }
        }
        return entries;
    }

    @Override
    public String render(Collection<Entry> entries) {
        return MarkdownReport.renderEntries(entries);
    }

    @Override
    public String renderSummary(Collection<Entry> entries) {
        return MarkdownReport.renderSummary(entries);
    }

    @Override
    public String renderProblem(String problem, boolean full) {
        return MarkdownReport.renderProblem(problem, full);
    }

    @Override
    public String line(Entry entry) {
        return switch (entry.outcome()) {
            case COMPARED -> {
                Comparison comparison = entry.comparison();
                boolean scored = entry.scored();
                ConfidenceInterval interval = comparison.interval();
                yield ExperimentResult.words(comparison.verdict()) + ": "
                        + ExperimentResult.value(scored, comparison.baselineMean()) + " -> "
                        + ExperimentResult.value(scored, comparison.candidateMean())
                        + (scored ? " average score, " : " of runs passed, ")
                        + ExperimentResult.delta(scored, comparison.difference()) + (scored ? ", " : " points, ")
                        + Math.round(interval.level() * 100) + "% interval "
                        + ExperimentResult.delta(scored, interval.lower()) + " to "
                        + ExperimentResult.delta(scored, interval.upper());
            }
            case SKIPPED -> "skipped: " + entry.reason();
            case STOPPED -> "stopped: " + entry.reason().lines().findFirst().orElse("");
        };
    }

    static String json(Entry entry) {
        StringBuilder json = new StringBuilder("{\n");
        json.append("  \"format\": ").append(FORMAT);
        field(json, "class", entry.className());
        field(json, "simpleName", entry.simpleName());
        field(json, "method", entry.method());
        field(json, "outcome", entry.outcome().name().toLowerCase(Locale.ROOT));
        if (entry.baseline() != null) {
            field(json, "baseline", entry.baseline());
        }
        if (entry.reason() != null) {
            field(json, "reason", entry.reason());
        }
        Comparison comparison = entry.comparison();
        if (comparison != null) {
            json.append(",\n  \"scored\": ").append(entry.scored());
            json.append(",\n  \"cases\": ").append(comparison.cases());
            json.append(",\n  \"runs\": ").append(entry.runs());
            field(json, "verdict", comparison.verdict().name());
            number(json, "baselineMean", comparison.baselineMean());
            number(json, "candidateMean", comparison.candidateMean());
            number(json, "difference", comparison.difference());
            number(json, "lower", comparison.interval().lower());
            number(json, "upper", comparison.interval().upper());
            number(json, "level", comparison.interval().level());
            field(json, "section", entry.section());
        }
        return json.append("\n}\n").toString();
    }

    static Entry parse(String text) {
        if (!(Json.parse(text) instanceof JsonObject object)) {
            throw new IllegalStateException("it isn't a JSON object");
        }
        Map<String, JsonValue> fields = object.members();
        int format = integer(fields, "format");
        if (format != FORMAT) {
            throw new IllegalStateException(format > FORMAT
                    ? "it was written by a later verdict4j, in format " + format + " where this one reads " + FORMAT
                            + ": use the same verdict4j version for the build plugin as for the tests"
                    : "format " + format + " isn't one any verdict4j wrote");
        }
        String className = string(fields, "class");
        String simpleName = string(fields, "simpleName");
        String method = string(fields, "method");
        String outcomeName = string(fields, "outcome");
        Outcome outcome = switch (outcomeName) {
            case "compared" -> Outcome.COMPARED;
            case "skipped" -> Outcome.SKIPPED;
            case "stopped" -> Outcome.STOPPED;
            default -> throw new IllegalStateException("\"outcome\" is \"" + outcomeName + "\"");
        };
        String baseline = fields.containsKey("baseline") ? string(fields, "baseline") : null;
        if (outcome != Outcome.COMPARED) {
            return new Entry(className, simpleName, method, outcome, baseline, string(fields, "reason"), false, 0, null,
                    null);
        }
        String verdictName = string(fields, "verdict");
        Verdict verdict;
        try {
            verdict = Verdict.valueOf(verdictName);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("\"verdict\" is \"" + verdictName + "\"");
        }
        ConfidenceInterval interval = new ConfidenceInterval(real(fields, "lower"), real(fields, "upper"),
                real(fields, "level"));
        // The verdict is the interval's, so a file where they disagree was changed by hand or broken.
        if (Verdict.of(interval) != verdict) {
            throw new IllegalStateException("its verdict, " + verdictName + ", isn't what its interval says");
        }
        Comparison comparison = new Comparison(integer(fields, "cases"), real(fields, "baselineMean"),
                real(fields, "candidateMean"), real(fields, "difference"), interval, verdict);
        return new Entry(className, simpleName, method, outcome, baseline, null, bool(fields, "scored"),
                integer(fields, "runs"), comparison, string(fields, "section"));
    }

    private static void field(StringBuilder json, String name, String value) {
        json.append(",\n  \"").append(name).append("\": ").append(Json.quote(value));
    }

    private static void number(StringBuilder json, String name, double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " is " + value);
        }
        json.append(",\n  \"").append(name).append("\": ").append(value);
    }

    private static String string(Map<String, JsonValue> fields, String name) {
        if (fields.get(name) instanceof JsonString s) {
            return s.value();
        }
        throw missing(fields, name, "a string");
    }

    private static boolean bool(Map<String, JsonValue> fields, String name) {
        if (fields.get(name) instanceof JsonBoolean b) {
            return b.value();
        }
        throw missing(fields, name, "true or false");
    }

    private static int integer(Map<String, JsonValue> fields, String name) {
        if (fields.get(name) instanceof JsonNumber n) {
            try {
                return Integer.parseInt(n.text());
            } catch (NumberFormatException e) {
                throw new IllegalStateException("\"" + name + "\" is " + n.text() + ", not a whole number");
            }
        }
        throw missing(fields, name, "a number");
    }

    private static double real(Map<String, JsonValue> fields, String name) {
        if (fields.get(name) instanceof JsonNumber n) {
            double value = Double.parseDouble(n.text());
            if (!Double.isFinite(value)) {
                throw new IllegalStateException("\"" + name + "\" is " + n.text());
            }
            return value;
        }
        throw missing(fields, name, "a number");
    }

    private static IllegalStateException missing(Map<String, JsonValue> fields, String name, String kind) {
        return new IllegalStateException(fields.containsKey(name)
                ? "\"" + name + "\" isn't " + kind : "it has no \"" + name + "\"");
    }
}

package io.github.fobrado21.verdict4j.internal;

import io.github.fobrado21.verdict4j.Comparison;
import io.github.fobrado21.verdict4j.ExperimentResult;
import io.github.fobrado21.verdict4j.Verdict;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Results files: one per comparison, written by the test JVM that ran it, so a build tool can gather
 * every JVM's comparisons into one report and decide whether the build passes. For verdict4j's own
 * modules: public only so they can reach it, with no compatibility promise.
 *
 * <p>The work is done in the core package, which can render a result and read JSON; it registers
 * itself here as it loads.
 */
public final class Results {

    private static final Pattern OURS = Pattern.compile(".+-[0-9a-f]{12}\\.json(\\..+\\.tmp)?");
    private static final Pattern UNSAFE = Pattern.compile("[^A-Za-z0-9._$-]");

    private static volatile Access access;

    private Results() {}

    /** What became of one comparison. */
    public enum Outcome {
        /** It ran and has a verdict. */
        COMPARED,
        /** It didn't run: nothing it reads changed, or an assumption failed. */
        SKIPPED,
        /** It stopped before a verdict: a failed model call, or a mistake in the test. */
        STOPPED
    }

    /**
     * One comparison, as its results file holds it.
     *
     * @param className the test class's binary name
     * @param simpleName the test class's simple name, for the report's title
     * @param baseline where a baseline from git came from, as {@code GitBaseline.toString} gives it; or null
     * @param reason why it was skipped or stopped; null once compared
     * @param comparison the verdict and its numbers; null unless compared
     * @param section the report's section for it, rendered where it ran, without its heading; null unless compared
     */
    public record Entry(String className, String simpleName, String method, Outcome outcome, String baseline,
            String reason, boolean scored, int runs, Comparison comparison, String section) {

        public Entry {
            Objects.requireNonNull(className, "className");
            Objects.requireNonNull(simpleName, "simpleName");
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(outcome, "outcome");
            if ((outcome == Outcome.COMPARED) != (comparison != null && section != null)) {
                throw new IllegalArgumentException("a comparison and a section come with a compared entry, and only then");
            }
            if ((outcome == Outcome.COMPARED) == (reason != null)) {
                throw new IllegalArgumentException("a reason comes with a skipped or stopped entry, and only then");
            }
        }

        /** The comparison's verdict, or null when it has none. */
        public Verdict verdict() {
            return comparison == null ? null : comparison.verdict();
        }
    }

    /** What the core package does for this class. */
    public interface Access {

        Entry compared(String className, String simpleName, String method, ExperimentResult result, String baseline);

        void write(Path directory, Entry entry) throws IOException;

        List<Entry> read(Path directory) throws IOException;

        String render(Collection<Entry> entries);

        String renderSummary(Collection<Entry> entries);

        String renderProblem(String problem, boolean full);

        String line(Entry entry);
    }

    /** Called once, by the core package. */
    public static void register(Access implementation) {
        synchronized (Results.class) {
            if (access != null) {
                throw new IllegalStateException("already registered");
            }
            access = Objects.requireNonNull(implementation, "implementation");
        }
    }

    /** A comparison that ran, with its section rendered now. */
    public static Entry compared(Class<?> testClass, String method, ExperimentResult result, String baseline) {
        return access().compared(testClass.getName(), testClass.getSimpleName(), method, result, baseline);
    }

    /** A comparison that didn't run, and why. */
    public static Entry skipped(Class<?> testClass, String method, String reason, String baseline) {
        return new Entry(testClass.getName(), testClass.getSimpleName(), method, Outcome.SKIPPED, baseline,
                Objects.requireNonNull(reason, "reason"), false, 0, null, null);
    }

    /** A comparison that stopped before a verdict, and why. */
    public static Entry stopped(Class<?> testClass, String method, String reason, String baseline) {
        return new Entry(testClass.getName(), testClass.getSimpleName(), method, Outcome.STOPPED, baseline,
                Objects.requireNonNull(reason, "reason"), false, 0, null, null);
    }

    /**
     * Writes the entry's file into {@code directory}, creating it if needed, replacing any earlier
     * file for the same comparison.
     */
    public static void write(Path directory, Entry entry) throws IOException {
        access().write(directory, entry);
    }

    /**
     * Every results file in {@code directory}; none when it doesn't exist.
     *
     * @throws IllegalStateException if a file can't be read, or was written by a newer verdict4j: a
     *     comparison left out could be one that got worse
     */
    public static List<Entry> read(Path directory) throws IOException {
        return access().read(directory);
    }

    /** The Markdown report of these comparisons, sorted by title. */
    public static String render(Collection<Entry> entries) {
        return access().render(entries);
    }

    /**
     * The report's overview: the verdicts, what stopped or was skipped, and where git baselines came
     * from, without a title or a section per comparison. Short enough for a pull request comment.
     */
    public static String renderSummary(Collection<Entry> entries) {
        return access().renderSummary(entries);
    }

    /**
     * A report with no verdicts in it, saying why: the results couldn't be used. With {@code full},
     * it has the report's title; without, it stands for the summary.
     */
    public static String renderProblem(String problem, boolean full) {
        return access().renderProblem(Objects.requireNonNull(problem, "problem"), full);
    }

    /** One line of plain text for a build log: the verdict and its numbers, or why there's none. */
    public static String line(Entry entry) {
        return access().line(entry);
    }

    /**
     * Each entry's title, {@code SimpleClass.method}, or the full class name for classes that share
     * a simple name, so no two comparisons read alike.
     */
    public static Map<Entry, String> titles(Collection<Entry> entries) {
        Map<String, Set<String>> classesBySimpleName = new HashMap<>();
        for (Entry entry : entries) {
            classesBySimpleName.computeIfAbsent(entry.simpleName(), name -> new HashSet<>()).add(entry.className());
        }
        Map<Entry, String> titles = new LinkedHashMap<>();
        for (Entry entry : entries) {
            boolean shared = classesBySimpleName.get(entry.simpleName()).size() > 1;
            titles.put(entry, (shared ? entry.className() : entry.simpleName()) + "." + entry.method());
        }
        return titles;
    }

    /**
     * The entry's file name: the test's simple name and method, then 12 hex digits of the SHA-256 of
     * the full names, so two classes sharing a simple name, or names that differ only in case on a
     * file system that ignores it, never share a file. Characters a file name can't hold everywhere,
     * as a Kotlin method name in backticks can, become underscores; the hash still tells them apart.
     */
    public static String fileName(Entry entry) {
        byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-256")
                    .digest((entry.className() + "#" + entry.method()).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK has SHA-256", e);
        }
        String readable = UNSAFE.matcher(entry.simpleName() + "." + entry.method()).replaceAll("_");
        return readable + "-" + HexFormat.of().formatHex(digest, 0, 6) + ".json";
    }

    /**
     * Whether a file of that name in a results directory is one verdict4j wrote: a results file,
     * or the temporary file of a write that didn't finish.
     */
    public static boolean written(String fileName) {
        return OURS.matcher(fileName).matches();
    }

    /**
     * The entries a build fails on: those whose verdict is in {@code failOn}, and, when it isn't
     * empty, those that stopped before a verdict, since nothing says they'd have passed.
     */
    public static List<Entry> failing(Collection<Entry> entries, Set<Verdict> failOn) {
        return entries.stream()
                .filter(entry -> entry.outcome() == Outcome.COMPARED ? failOn.contains(entry.verdict())
                        : entry.outcome() == Outcome.STOPPED && !failOn.isEmpty())
                .toList();
    }

    private static Access access() {
        Access current = access;
        if (current == null) {
            try {
                // Its static initializer registers it.
                Class.forName("io.github.fobrado21.verdict4j.ResultFiles", true, Results.class.getClassLoader());
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException("verdict4j-core is incomplete", e);
            }
            current = access;
        }
        return current;
    }
}

package io.github.fobrado21.verdict4j.junit;

import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.CaseFile;
import io.github.fobrado21.verdict4j.Experiment;
import io.github.fobrado21.verdict4j.ExperimentResult;
import io.github.fobrado21.verdict4j.GitBaseline;
import io.github.fobrado21.verdict4j.PairedBootstrap;
import io.github.fobrado21.verdict4j.ResponseCache;
import io.github.fobrado21.verdict4j.RunFailedException;
import io.github.fobrado21.verdict4j.Verdict;
import io.github.fobrado21.verdict4j.internal.Results;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.extension.ExtensionConfigurationException;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolutionException;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;
import org.junit.platform.commons.support.AnnotationSupport;
import org.junit.platform.commons.support.HierarchyTraversalMode;
import org.junit.platform.commons.support.ReflectionSupport;
import org.opentest4j.TestAbortedException;

/**
 * Runs {@link Cases} methods. JUnit's own call of the method is skipped; instead the method is
 * called once per case, run and version through {@link Experiment}, so the whole comparison is one
 * test. Uses only API that exists from JUnit 5.10 on.
 */
final class VerdictExtension implements ParameterResolver, InvocationInterceptor {

    private static final String REPORT_KEY = "verdict4j";
    private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace.create(VerdictExtension.class);

    /** JUnit configuration parameter: where the Markdown report goes; empty turns it off. */
    static final String REPORT_FILE = "verdict4j.report.file";

    /**
     * JUnit configuration parameter: where each comparison's results file goes, for the Maven plugin
     * to gather; empty turns them off.
     */
    static final String RESULTS_DIR = "verdict4j.results.dir";

    /**
     * A system property Gradle sets in its test JVMs. Their output belongs in {@code build}: a
     * {@code target} directory there is a stray one, which a Gradle project's .gitignore doesn't cover.
     */
    static final String GRADLE_WORKER = "org.gradle.test.worker";

    /**
     * JUnit configuration parameter: "memory" (the default) keeps answers for the test run, "disk" also
     * in files for later runs, "off" doesn't keep them.
     */
    static final String CACHE = "verdict4j.cache";

    /**
     * JUnit configuration parameter: a git ref, such as origin/main. A test class with a
     * {@code @Candidate} and no {@code @Baseline} is then compared with its files at that ref.
     */
    static final String BASELINE_REF = "verdict4j.baseline.ref";

    /** JUnit configuration parameter: the git working tree's directory, if not the current one. */
    static final String BASELINE_DIR = "verdict4j.baseline.dir";

    /** JUnit configuration parameter: resource directories, comma-separated, relative to that directory. */
    static final String RESOURCE_DIRS = "verdict4j.resource.dirs";

    /**
     * JUnit configuration parameter: the level of every comparison's interval, 0.95 by default. A
     * higher one, such as 0.99, raises fewer false alarms and catches fewer real changes.
     */
    static final String LEVEL = "verdict4j.level";

    /**
     * JUnit configuration parameter: how long a run may take, such as "5 m", before it stops the
     * comparison instead of holding up the build. No limit by default.
     */
    static final String RUN_TIMEOUT = "verdict4j.run.timeout";

    private static final Pattern DURATION =
            Pattern.compile("([1-9][0-9]{0,8}) ?(ms|s|min|m|h)", Pattern.CASE_INSENSITIVE);

    /** JUnit configuration parameter: the directory of a "disk" cache. */
    static final String CACHE_DIR = "verdict4j.cache.dir";
    static final String DEFAULT_CACHE_DIR = ".verdict4j/cache";

    @Override
    public boolean supportsParameter(ParameterContext parameter, ExtensionContext context) {
        return AnnotationSupport.isAnnotated(parameter.getDeclaringExecutable(), Cases.class);
    }

    // JUnit resolves parameters before calling interceptTestMethod, which then skips that call. So
    // these values are never used; the real ones are passed for every run.
    @Override
    public Object resolveParameter(ParameterContext parameter, ExtensionContext context) {
        Method method = (Method) parameter.getDeclaringExecutable();
        String problem = signatureProblem(method);
        if (problem != null) {
            throw new ParameterResolutionException(problem);
        }
        return null;
    }

    @Override
    public void interceptTestMethod(Invocation<Void> invocation, ReflectiveInvocationContext<Method> invocationContext,
            ExtensionContext context) throws Throwable {
        Method method = invocationContext.getExecutable();
        Optional<Cases> settings = AnnotationSupport.findAnnotation(method, Cases.class);
        if (settings.isEmpty()) {
            invocation.proceed();
            return;
        }
        invocation.skip();

        Class<?> testClass = context.getRequiredTestClass();
        // Every comparison leaves a results file, whatever became of it, so a report gathered from
        // them can't look clean while a test failed.
        String baselineFrom = null;
        boolean recorded = false;
        try {
            Object instance = invocationContext.getTarget().orElse(null);
            String problem = signatureProblem(method);
            if (problem != null) {
                throw new ExtensionConfigurationException(problem);
            }
            Method baselineMethod = versionMethod(testClass, Baseline.class);
            Method candidateMethod = versionMethod(testClass, Candidate.class);
            if (candidateMethod == null) {
                throw new ExtensionConfigurationException(
                        testClass.getSimpleName() + " needs a method annotated @Candidate that returns the candidate version");
            }
            Object baseline;
            Object candidate;
            if (baselineMethod != null) {
                baseline = invokeVersion(baselineMethod, instance, method);
                candidate = invokeVersion(candidateMethod, instance, method);
            } else {
                GitBaseline git = gitBaseline(context, testClass);
                baselineFrom = git.toString();
                GitBaseline.Versions<Object> versions = fromGit(git, testClass, instance, candidateMethod, method);
                baseline = versions.baseline();
                candidate = versions.candidate();
            }
            List<Case> cases = cases(testClass, settings.get().value());
            PairedBootstrap bootstrap = bootstrap(context);
            Optional<Duration> runTimeout = runTimeout(context.getConfigurationParameter(RUN_TIMEOUT));

            Experiment experiment;
            try {
                experiment = Experiment.of(cases).withRuns(settings.get().runs())
                        .withConcurrency(settings.get().concurrency());
                ResponseCache cache = cache(context);
                if (cache != null) {
                    experiment = experiment.withCache(cache);
                }
            } catch (IllegalArgumentException e) {
                throw new ExtensionConfigurationException(settings.get().value() + ": " + e.getMessage(), e);
            }
            if (bootstrap != null) {
                experiment = experiment.withBootstrap(bootstrap);
            }
            if (runTimeout.isPresent()) {
                experiment = experiment.withRunTimeout(runTimeout.get());
            }
            ExperimentResult result;
            try {
                if (method.getParameterCount() == 3) {
                    result = experiment.compareScores(baseline, candidate, (c, version) -> {
                        Score score = new Score();
                        ReflectionSupport.invokeMethod(method, instance, c, version, score);
                        return score.value(method.getName(), c);
                    });
                } else {
                    result = experiment.compare(baseline, candidate,
                            (c, version) -> ReflectionSupport.invokeMethod(method, instance, c, version));
                }
            } catch (RunFailedException e) {
                // A failed assumption (say, no API key for a real model) skips the test, as anywhere else.
                if (e.getCause() instanceof TestAbortedException aborted) {
                    throw aborted;
                }
                throw e;
            }

            String summary = result.summary();
            context.publishReportEntry(REPORT_KEY, summary);
            System.out.println("verdict4j: " + testClass.getSimpleName() + "." + method.getName()
                    + (baselineFrom == null ? "" : ", baseline from " + baselineFrom) + "\n"
                    + summary.lines().map(line -> "  " + line).collect(Collectors.joining("\n")));
            recorded = true;
            String from = baselineFrom;
            record(context, testClass, method, () -> Results.compared(testClass, method.getName(), result, from));

            if (result.everyRunFailed()) {
                throw new AssertionError("every run failed on both sides, so the test itself is probably broken\n" + summary);
            }
            Verdict verdict = result.comparison().verdict();
            if (Arrays.asList(settings.get().failOn()).contains(verdict)) {
                throw new AssertionError("the verdict is \"" + words(verdict) + "\", which this test fails on\n" + summary);
            }
        } catch (TestAbortedException e) {
            String from = baselineFrom;
            record(context, testClass, method, () -> Results.skipped(testClass, method.getName(), reason(e), from));
            throw e;
        } catch (Throwable e) {
            if (!recorded) {
                String from = baselineFrom;
                record(context, testClass, method, () -> Results.stopped(testClass, method.getName(), reason(e), from));
            }
            throw e;
        }
    }

    // Kept whole in the results file, within reason: the report cuts it shorter. A run that failed
    // says which; its cause says why, such as the model call's error.
    static String reason(Throwable e) {
        String message = e.getMessage() == null || e.getMessage().isBlank() ? e.toString() : e.getMessage();
        Throwable cause = e.getCause();
        if (cause != null && (cause.getMessage() == null || !message.contains(cause.getMessage()))) {
            message += ": " + cause;
        }
        return message.length() <= 2_000 ? message : message.substring(0, 2_000) + "…";
    }

    // The run's report and this comparison's results file. They're verdict4j's own bookkeeping, so
    // nothing in them may fail a comparison that worked, or take the place of the exception a test
    // failed with: whatever goes wrong, even building the entry, or a jar of another verdict4j
    // version (a LinkageError), is a warning.
    private static void record(ExtensionContext context, Class<?> testClass, Method method,
            Supplier<Results.Entry> entryOf) {
        Results.Entry entry;
        try {
            entry = entryOf.get();
        } catch (RuntimeException | LinkageError e) {
            System.err.println("verdict4j: couldn't record " + testClass.getSimpleName() + "." + method.getName()
                    + " in the report or its results file: " + e);
            return;
        }
        try {
            Optional<Path> file = reportFile(context.getConfigurationParameter(REPORT_FILE));
            if (file.isPresent()) {
                context.getRoot().getStore(NAMESPACE)
                        .getOrComputeIfAbsent(RunReport.class.getName(), key -> new RunReport(file.get()), RunReport.class)
                        .add(entry);
            }
        } catch (RuntimeException | LinkageError e) {
            System.err.println("verdict4j: couldn't write the report: " + e);
        }
        Optional<Path> results = resultsDir(context.getConfigurationParameter(RESULTS_DIR));
        if (results.isPresent()) {
            try {
                Results.write(results.get(), entry);
            } catch (IOException | RuntimeException | LinkageError e) {
                System.err.println("verdict4j: couldn't write the results file of " + entry.simpleName() + "."
                        + entry.method() + " to " + results.get().toAbsolutePath() + ": " + e);
            }
        }
    }

    // One cache per test run, like the report: a second @Cases method over the same versions takes
    // the first one's answers instead of paying for them again. On disk, so does the next run.
    private static ResponseCache cache(ExtensionContext context) {
        Optional<String> chosen = context.getConfigurationParameter(CACHE).map(String::trim);
        Optional<String> directory = context.getConfigurationParameter(CACHE_DIR).map(String::trim);
        if (directory.isPresent() && chosen.isEmpty()) {
            // Someone who set only the directory would think answers are kept, and pay on every run. An
            // explicit "off" or "memory" beside it is a choice, such as one fresh run.
            throw new ExtensionConfigurationException(CACHE_DIR + " is set, but " + CACHE
                    + " isn't: set " + CACHE + "=disk to keep answers there");
        }
        String setting = chosen.orElse("memory");
        ExtensionContext.Store store = context.getRoot().getStore(NAMESPACE);
        switch (setting) {
            case "memory":
                return store.getOrComputeIfAbsent(ResponseCache.class.getName(), key -> ResponseCache.inMemory(),
                        ResponseCache.class);
            case "disk":
                Path path = Path.of(directory.filter(dir -> !dir.isEmpty()).orElse(DEFAULT_CACHE_DIR));
                try {
                    return store.getOrComputeIfAbsent(ResponseCache.class.getName(), key -> ResponseCache.onDisk(path),
                            ResponseCache.class);
                } catch (UncheckedIOException e) {
                    throw new ExtensionConfigurationException(e.getMessage() + ": " + e.getCause(), e);
                }
            case "off":
                return null;
            default:
                throw new ExtensionConfigurationException(
                        CACHE + " must be \"memory\", \"disk\" or \"off\", got \"" + setting + "\"");
        }
    }

    // One level for the whole run, so a build that fails on "worse" can ask for stronger evidence
    // when it has many comparisons: each one can raise a false alarm.
    private static PairedBootstrap bootstrap(ExtensionContext context) {
        Optional<String> setting = context.getConfigurationParameter(LEVEL).map(String::trim);
        if (setting.isEmpty() || setting.get().isEmpty()) {
            return null;
        }
        try {
            return new PairedBootstrap().withLevel(Double.parseDouble(setting.get()));
        } catch (IllegalArgumentException e) {
            throw new ExtensionConfigurationException(LEVEL + " must be a number between 0 and 1, such as 0.99; got \""
                    + setting.get() + "\"", e);
        }
    }

    // A unit is required: a bare "300" could be meant as seconds or as milliseconds.
    static Optional<Duration> runTimeout(Optional<String> setting) {
        String value = setting.map(String::trim).orElse("");
        if (value.isEmpty()) {
            return Optional.empty();
        }
        Matcher matcher = DURATION.matcher(value);
        if (!matcher.matches()) {
            throw new ExtensionConfigurationException(RUN_TIMEOUT + " must be a whole number and a unit, ms, s, "
                    + "m (or min) or h, such as \"90 s\" or \"5 m\"; got \"" + value + "\"");
        }
        long amount = Long.parseLong(matcher.group(1));
        return Optional.of(switch (matcher.group(2).toLowerCase(Locale.ROOT)) {
            case "ms" -> Duration.ofMillis(amount);
            case "s" -> Duration.ofSeconds(amount);
            case "m", "min" -> Duration.ofMinutes(amount);
            default -> Duration.ofHours(amount);
        });
    }

    static Optional<Path> reportFile(Optional<String> setting) {
        return reportFile(setting, underGradle());
    }

    static Optional<Path> reportFile(Optional<String> setting, boolean gradle) {
        String value = setting.orElse(outputDir(gradle) + "/report.md").trim();
        return value.isEmpty() ? Optional.empty() : Optional.of(Path.of(value));
    }

    static Optional<Path> resultsDir(Optional<String> setting) {
        return resultsDir(setting, underGradle());
    }

    static Optional<Path> resultsDir(Optional<String> setting, boolean gradle) {
        String value = setting.orElse(outputDir(gradle) + "/results").trim();
        return value.isEmpty() ? Optional.empty() : Optional.of(Path.of(value));
    }

    // Relative to the test JVM's working directory, which both Maven and Gradle set to the module's.
    private static String outputDir(boolean gradle) {
        return gradle ? "build/verdict4j" : "target/verdict4j";
    }

    private static boolean underGradle() {
        return System.getProperty(GRADLE_WORKER) != null;
    }

    private static String words(Verdict verdict) {
        return switch (verdict) {
            case BETTER -> "better";
            case WORSE -> "worse";
            case CANT_TELL -> "can't tell yet";
        };
    }

    private static String signatureProblem(Method method) {
        Class<?>[] types = method.getParameterTypes();
        boolean passFail = types.length == 2;
        boolean scored = types.length == 3 && types[2] == Score.class;
        if (!(passFail || scored) || !types[0].isAssignableFrom(Case.class)) {
            String name = method.getName();
            return name + " must take the case and the version, as in " + name + "(Case c, PromptUnderTest reply), "
                    + "or a Score as well to record a number for each run: " + name
                    + "(Case c, PromptUnderTest reply, Score score)";
        }
        if (types[1].isPrimitive()) {
            return method.getName() + " takes a " + types[1] + " as its version, which can't be one";
        }
        return null;
    }

    // The @Candidate built twice, from the working tree and with its files at the ref. A comparison
    // whose files didn't change is skipped: it would cost the calls of an A/A run, and with no real
    // change still call a winner about 1 time in 20.
    private static GitBaseline.Versions<Object> fromGit(GitBaseline git, Class<?> testClass, Object instance,
            Method candidateMethod, Method casesMethod) {
        GitBaseline.Versions<Object> versions;
        try {
            versions = git.versions(() -> invokeVersion(candidateMethod, instance, casesMethod));
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new ExtensionConfigurationException(e.getMessage(), e);
        }
        String name = testClass.getSimpleName() + "." + casesMethod.getName();
        if (versions.read().isEmpty()) {
            throw new ExtensionConfigurationException("@Candidate method " + candidateMethod.getName() + "() read no file "
                    + "through PromptFile.read or PromptUnderTest.fromResource while it ran, so at " + git.ref()
                    + " it's the same version and there's nothing to compare. Read its prompt inside the method, not into "
                    + "a field beforehand or when the version is called, or add a @Baseline");
        }
        if (!versions.added().isEmpty()) {
            skip(name, String.join(", ", versions.added()) + (versions.added().size() == 1 ? " is" : " are")
                    + " new since " + git + ", so there's nothing to compare with");
        }
        if (versions.changed().isEmpty()) {
            skip(name, "unchanged since " + git + " (" + String.join(", ", versions.read()) + "), so there's nothing to compare");
        }
        return versions;
    }

    private static void skip(String name, String reason) {
        System.out.println("verdict4j: " + name + " skipped: " + reason);
        throw new TestAbortedException(reason);
    }

    // Resolved once per test run, so every class compares with the same commit and a missing ref
    // fails before any model call.
    private static GitBaseline gitBaseline(ExtensionContext context, Class<?> testClass) {
        String ref = context.getConfigurationParameter(BASELINE_REF).map(String::trim).orElse("");
        if (ref.isEmpty()) {
            throw new ExtensionConfigurationException(testClass.getSimpleName() + " needs a method annotated @Baseline "
                    + "that returns the baseline version, or " + BASELINE_REF + " set to a git ref, such as origin/main, "
                    + "to compare the @Candidate with its files at that ref");
        }
        Path directory = Path.of(context.getConfigurationParameter(BASELINE_DIR).map(String::trim).orElse(""));
        Optional<List<Path>> dirs = context.getConfigurationParameter(RESOURCE_DIRS)
                .map(value -> Arrays.stream(value.split(",")).map(String::trim).filter(dir -> !dir.isEmpty())
                        .map(Path::of).toList());
        try {
            return context.getRoot().getStore(NAMESPACE).getOrComputeIfAbsent(
                    GitBaseline.class.getName() + " " + ref + " " + directory.toAbsolutePath() + " " + dirs,
                    key -> {
                        GitBaseline git = GitBaseline.of(ref, directory);
                        return dirs.isPresent() ? git.withResourceDirs(dirs.get()) : git;
                    }, GitBaseline.class);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new ExtensionConfigurationException(e.getMessage(), e);
        }
    }

    /** The one method with {@code marker}, checked, or null if there's none. */
    private static Method versionMethod(Class<?> testClass, Class<? extends Annotation> marker) {
        String name = "@" + marker.getSimpleName();
        List<Method> methods = AnnotationSupport.findAnnotatedMethods(testClass, marker, HierarchyTraversalMode.TOP_DOWN);
        if (methods.isEmpty()) {
            return null;
        }
        if (methods.size() > 1) {
            throw new ExtensionConfigurationException(testClass.getSimpleName() + " has more than one " + name
                    + " method: " + methods.stream().map(Method::getName).collect(Collectors.joining(", ")));
        }
        Method method = methods.get(0);
        if (method.getParameterCount() != 0 || method.getReturnType() == void.class) {
            throw new ExtensionConfigurationException(
                    name + " method " + method.getName() + "() must take no parameters and return the version");
        }
        return method;
    }

    private static Object invokeVersion(Method method, Object instance, Method casesMethod) {
        String name = "@" + (method.isAnnotationPresent(Baseline.class) ? "Baseline" : "Candidate");
        Object target = Modifier.isStatic(method.getModifiers()) ? null : instance;
        Object version = ReflectionSupport.invokeMethod(method, target);
        if (version == null) {
            throw new ExtensionConfigurationException(name + " method " + method.getName() + "() returned null");
        }
        Class<?> expected = casesMethod.getParameterTypes()[1];
        if (!expected.isInstance(version)) {
            throw new ExtensionConfigurationException(casesMethod.getName() + " takes a " + expected.getSimpleName()
                    + ", but " + name + " returned a " + version.getClass().getSimpleName());
        }
        return version;
    }

    private static List<Case> cases(Class<?> testClass, String file) {
        String path = file.startsWith("/") ? file.substring(1) : file;
        try (InputStream in = testClass.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new ExtensionConfigurationException(
                        "case file " + path + " isn't on the test classpath; put it under src/test/resources/" + path);
            }
            return CaseFile.read(in, path);
        } catch (IllegalArgumentException e) {
            throw new ExtensionConfigurationException(e.getMessage(), e);
        } catch (IOException e) {
            throw new UncheckedIOException("couldn't read case file " + path, e);
        }
    }
}

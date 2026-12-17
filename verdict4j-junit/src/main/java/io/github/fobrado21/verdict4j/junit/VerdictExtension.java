package io.github.fobrado21.verdict4j.junit;

import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.CaseFile;
import io.github.fobrado21.verdict4j.Experiment;
import io.github.fobrado21.verdict4j.ExperimentResult;
import io.github.fobrado21.verdict4j.ResponseCache;
import io.github.fobrado21.verdict4j.RunFailedException;
import io.github.fobrado21.verdict4j.Verdict;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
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
    static final String DEFAULT_REPORT_FILE = "target/verdict4j/report.md";

    /**
     * JUnit configuration parameter: "memory" (the default) keeps answers for the test run, "disk" also
     * in files for later runs, "off" doesn't keep them.
     */
    static final String CACHE = "verdict4j.cache";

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
        Object instance = invocationContext.getTarget().orElse(null);
        String problem = signatureProblem(method);
        if (problem != null) {
            throw new ExtensionConfigurationException(problem);
        }
        Object baseline = version(testClass, instance, Baseline.class, method);
        Object candidate = version(testClass, instance, Candidate.class, method);
        List<Case> cases = cases(testClass, settings.get().value());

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
        System.out.println("verdict4j: " + testClass.getSimpleName() + "." + method.getName() + "\n"
                + summary.lines().map(line -> "  " + line).collect(Collectors.joining("\n")));
        report(context, testClass, method, result);

        if (result.everyRunFailed()) {
            throw new AssertionError("every run failed on both sides, so the test itself is probably broken\n" + summary);
        }
        Verdict verdict = result.comparison().verdict();
        if (Arrays.asList(settings.get().failOn()).contains(verdict)) {
            throw new AssertionError("the verdict is \"" + words(verdict) + "\", which this test fails on\n" + summary);
        }
    }

    // One report per test run: the root context's store lives exactly that long.
    private static void report(ExtensionContext context, Class<?> testClass, Method method, ExperimentResult result) {
        try {
            Optional<Path> file = reportFile(context.getConfigurationParameter(REPORT_FILE));
            if (file.isPresent()) {
                context.getRoot().getStore(NAMESPACE)
                        .getOrComputeIfAbsent(RunReport.class.getName(), key -> new RunReport(file.get()), RunReport.class)
                        .add(testClass, method.getName(), result);
            }
        } catch (RuntimeException e) {
            System.err.println("verdict4j: couldn't write the report: " + e);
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

    static Optional<Path> reportFile(Optional<String> setting) {
        String value = setting.orElse(DEFAULT_REPORT_FILE).trim();
        return value.isEmpty() ? Optional.empty() : Optional.of(Path.of(value));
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

    private static Object version(Class<?> testClass, Object instance, Class<? extends Annotation> marker,
            Method casesMethod) {
        String name = "@" + marker.getSimpleName();
        List<Method> methods = AnnotationSupport.findAnnotatedMethods(testClass, marker, HierarchyTraversalMode.TOP_DOWN);
        if (methods.isEmpty()) {
            throw new ExtensionConfigurationException(testClass.getSimpleName() + " needs a method annotated "
                    + name + " that returns the " + marker.getSimpleName().toLowerCase(Locale.ROOT) + " version");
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

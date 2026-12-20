package io.github.fobrado21.verdict4j.junit;

import io.github.fobrado21.verdict4j.Experiment;
import io.github.fobrado21.verdict4j.Verdict;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Turns a method into a verdict4j comparison. Every case in the file runs {@link #runs()} times on
 * the {@link Baseline} and on the {@link Candidate}, and the method shows up as one test that
 * prints the verdict.
 *
 * <pre>
 * &#64;Baseline  static PromptUnderTest before() { return PromptUnderTest.fromResource("prompts/v1.txt", model); }
 * &#64;Candidate static PromptUnderTest after()  { return PromptUnderTest.fromResource("prompts/v2.txt", model); }
 *
 * &#64;Cases("cases/support.jsonl")
 * void answersWithTheOrderNumber(Case c, PromptUnderTest reply) {
 *     check(reply.run(c.input())).contains(c.expected("orderNumber"));
 * }
 * </pre>
 *
 * <p>The method takes the case and the version, in that order. A run passes if the method returns
 * and fails at the first failed check (any {@link AssertionError}); any other exception stops the
 * comparison. To score each run with a number instead, a 1-5 judge score say, add a third parameter,
 * a {@link Score}, and record into it. Either way the method returns {@code void}: JUnit never
 * runs a test method that returns a value. {@code @Cases} is already a {@code @Test}, so don't add one. {@code @BeforeEach}
 * and {@code @AfterEach} run once around all the runs, and every run shares one test instance.
 * Runs go one at a time unless {@link #concurrency()} says otherwise. The JUnit configuration
 * parameter {@code verdict4j.run.timeout}, such as {@code 5 m}, stops a comparison whose run takes
 * longer, instead of waiting on a call that never returns.
 *
 * <p>Every comparison in the run also goes into one Markdown report, {@code target/verdict4j/report.md}
 * by default, or {@code build/verdict4j/report.md} when Gradle runs the tests. The JUnit
 * configuration parameter {@code verdict4j.report.file} moves it, and an empty
 * value turns it off. The report covers one test JVM: with several (Surefire's {@code forkCount} above
 * 1, or {@code reuseForks=false}), it keeps only the last one's comparisons.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Test
@ExtendWith(VerdictExtension.class)
public @interface Cases {

    /**
     * The case file on the test classpath, from its root: {@code "cases/support.jsonl"} is
     * {@code src/test/resources/cases/support.jsonl}. See {@code CaseFile} for the format.
     */
    String value();

    /** How many times each case runs on each version. */
    int runs() default Experiment.DEFAULT_RUNS;

    /**
     * How many runs may be in flight at once. The default, 1, runs them one after another, on the
     * test's own thread. Above 1, the method is called from several of verdict4j's threads at the
     * same time on the same test instance, so it must not change shared state, and anything tied to
     * the test's thread (a transaction, a security context, logging MDC) isn't there. The verdict is
     * the same either way.
     */
    int concurrency() default 1;

    /**
     * The verdicts that fail the test. By default none do: the verdict is printed and the test
     * passes, unless every run failed on both sides, which means the test itself is broken.
     *
     * <p>{@code failOn = Verdict.WORSE} fails on a confident regression. Expect an occasional false
     * alarm: even with no real change, about 1 test in 30 comes out "worse" at 40 cases, and more
     * with fewer cases. {@code failOn = {Verdict.WORSE, Verdict.CANT_TELL}} demands a confident
     * improvement.
     */
    Verdict[] failOn() default {};
}

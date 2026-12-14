package io.github.fobrado21.verdict4j;

/**
 * One run of one case on one version: get an answer from {@code version} and check it.
 *
 * <p>The run passes if this returns and fails at the first {@link AssertionError}: a failed
 * {@link Checks check}, or an assertion from AssertJ, JUnit or any other library. Any other
 * exception means the run couldn't happen (the model call failed, say) and stops the comparison.
 *
 * @param <V> what a version is: a {@link PromptUnderTest}, a model, or your own pipeline
 */
@FunctionalInterface
public interface CaseRun<V> {

    void run(Case testCase, V version) throws Exception;
}

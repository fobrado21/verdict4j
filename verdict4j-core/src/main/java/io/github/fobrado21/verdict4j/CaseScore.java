package io.github.fobrado21.verdict4j;

/**
 * One run of one case on one version, scored with a number: a 1-5 judge score, a length, anything
 * where higher is better. For a measure where lower is better, return it negated.
 *
 * <p>Throw only when the run couldn't happen (the model call failed, say); that stops the
 * comparison. So does a failed check: in a scored run it can't count as a score, and turning it
 * into a 0 would skew the result. A score that isn't a finite number stops it too.
 *
 * @param <V> what a version is: a {@link PromptUnderTest}, a model, or your own pipeline
 */
@FunctionalInterface
public interface CaseScore<V> {
    double score(Case testCase, V version) throws Exception;
}

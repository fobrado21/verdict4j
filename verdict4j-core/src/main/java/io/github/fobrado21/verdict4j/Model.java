package io.github.fobrado21.verdict4j;

/**
 * Something that answers a prompt: an LLM behind a provider SDK, a local model, or a fake in tests.
 *
 * <p>verdict4j calls it many times per comparison, and may do so from several threads, so
 * implementations should be thread-safe.
 */
@FunctionalInterface
public interface Model {

    /**
     * Sends one request and waits for the complete reply. Throw if the call fails; verdict4j
     * doesn't retry, and a failed call stops the comparison.
     */
    ModelResponse generate(ModelRequest request);
}

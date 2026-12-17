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

    /**
     * This model, with what each answer cost worked out from its token counts at {@code price}. It
     * replaces any cost the model reported, so the last price given wins. An answer without token
     * counts keeps an unknown cost; it's never taken as free.
     */
    default Model withPrice(Price price) {
        return new PricedModel(this, price);
    }

    /**
     * This model, under a name that says which model and which settings answer, such as
     * {@code "gpt-4o-mini-2024-07-18, temperature 1"}. A {@link ResponseCache#onDisk disk cache}
     * keeps answers only for named models, and the name is all it knows of them: change the name
     * whenever the model or a setting changes, or it will replay the old answers as this model's.
     * A dated model version is safer than an alias the provider moves to new versions.
     *
     * <p>The name doesn't change how the model answers, and works with {@link #withPrice} in either
     * order; the last name given wins.
     *
     * @throws IllegalArgumentException if {@code name} is blank
     */
    default Model named(String name) {
        return new NamedModel(this, name);
    }
}

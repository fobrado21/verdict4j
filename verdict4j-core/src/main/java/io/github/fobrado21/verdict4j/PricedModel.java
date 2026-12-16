package io.github.fobrado21.verdict4j;

import java.util.Objects;

/** A model whose answers carry their cost, worked out from their token counts. See {@link Model#withPrice}. */
final class PricedModel implements Model {

    private final Model model;
    private final Price price;

    PricedModel(Model model, Price price) {
        this.model = Objects.requireNonNull(model, "model");
        this.price = Objects.requireNonNull(price, "price");
    }

    @Override
    public ModelResponse generate(ModelRequest request) {
        return price(Objects.requireNonNull(model.generate(request), () -> model + " returned no response"));
    }

    /** The model under any prices: what a {@link ResponseCache} keys on, so a new price needs no new call. */
    static Model unpriced(Model model) {
        Model inner = model;
        while (inner instanceof PricedModel priced) {
            inner = priced.model;
        }
        return inner;
    }

    /** {@code response} as {@code model} would have returned it: priced by its outermost price, if any. */
    static ModelResponse priced(Model model, ModelResponse response) {
        return model instanceof PricedModel priced ? priced.price(response) : response;
    }

    private ModelResponse price(ModelResponse response) {
        if (response.inputTokens().isEmpty() || response.outputTokens().isEmpty()) {
            return response;
        }
        return response.withCostUsd(
                price.costUsd(response.inputTokens().getAsLong(), response.outputTokens().getAsLong()));
    }

    @Override
    public String toString() {
        return model + " at " + price;
    }
}

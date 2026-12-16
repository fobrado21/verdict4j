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
        ModelResponse response = Objects.requireNonNull(model.generate(request), () -> model + " returned no response");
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

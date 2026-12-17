package io.github.fobrado21.verdict4j;

import java.util.Objects;

/** A model with a name that says which model and settings answer. See {@link Model#named}. */
final class NamedModel implements Model {

    private final Model model;
    private final String name;

    NamedModel(Model model, String name) {
        this.model = Objects.requireNonNull(model, "model");
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("a model's name can't be blank");
        }
        this.name = name;
    }

    @Override
    public ModelResponse generate(ModelRequest request) {
        return model.generate(request);
    }

    Model model() {
        return model;
    }

    /** The name given last, looking through any prices, or null for a model without one. */
    static String nameOf(Model model) {
        Model layer = model;
        while (true) {
            if (layer instanceof NamedModel named) {
                return named.name;
            } else if (layer instanceof PricedModel priced) {
                layer = priced.model();
            } else {
                return null;
            }
        }
    }

    @Override
    public String toString() {
        return name;
    }
}

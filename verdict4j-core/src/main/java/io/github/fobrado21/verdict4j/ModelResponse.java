package io.github.fobrado21.verdict4j;

import java.util.Objects;

/**
 * What a {@link Model} answered.
 *
 * <p>Created through {@link #of} rather than a constructor, so token counts and the like can be
 * added later without breaking existing providers.
 */
public final class ModelResponse {

    private final String text;

    private ModelResponse(String text) {
        this.text = text;
    }

    public static ModelResponse of(String text) {
        return new ModelResponse(Objects.requireNonNull(text, "text"));
    }

    public String text() {
        return text;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ModelResponse that && text.equals(that.text);
    }

    @Override
    public int hashCode() {
        return text.hashCode();
    }

    @Override
    public String toString() {
        return "ModelResponse[text=" + text + "]";
    }
}

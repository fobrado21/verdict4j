package io.github.fobrado21.verdict4j;

import java.util.Objects;
import java.util.OptionalDouble;
import java.util.OptionalLong;

/**
 * What a {@link Model} answered, and what it cost when the provider says.
 *
 * <p>Token counts and the cost are optional: a provider may not report them, and an unknown count
 * is never treated as zero. Created through {@link #of} rather than a constructor, so more can be
 * added later without breaking existing providers.
 */
public final class ModelResponse {

    private static final long UNKNOWN_TOKENS = -1;

    private final String text;
    private final long inputTokens;
    private final long outputTokens;
    private final double costUsd;

    private ModelResponse(String text, long inputTokens, long outputTokens, double costUsd) {
        this.text = text;
        this.inputTokens = inputTokens;
        this.outputTokens = outputTokens;
        this.costUsd = costUsd;
    }

    /** An answer without token counts, so its cost is unknown too. */
    public static ModelResponse of(String text) {
        return new ModelResponse(Objects.requireNonNull(text, "text"), UNKNOWN_TOKENS, UNKNOWN_TOKENS, Double.NaN);
    }

    /**
     * An answer with the provider's token counts, which a {@link Price} turns into a cost.
     *
     * @param inputTokens the tokens of the request: system prompt and user message
     * @param outputTokens the tokens of the answer, including any reasoning the provider bills
     */
    public static ModelResponse of(String text, long inputTokens, long outputTokens) {
        Objects.requireNonNull(text, "text");
        if (inputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException(
                    "token counts can't be negative, got " + inputTokens + " in and " + outputTokens + " out");
        }
        return new ModelResponse(text, inputTokens, outputTokens, Double.NaN);
    }

    /** A copy that cost {@code costUsd} US dollars. {@link Model#withPrice} sets this for you. */
    public ModelResponse withCostUsd(double costUsd) {
        if (!(costUsd >= 0) || Double.isInfinite(costUsd)) {
            throw new IllegalArgumentException("a cost must be a finite amount, 0 or more, got " + costUsd);
        }
        return new ModelResponse(text, inputTokens, outputTokens, costUsd);
    }

    public String text() {
        return text;
    }

    /** The request's tokens as the provider counted them, if it said. */
    public OptionalLong inputTokens() {
        return inputTokens == UNKNOWN_TOKENS ? OptionalLong.empty() : OptionalLong.of(inputTokens);
    }

    /** The answer's tokens as the provider counted them, if it said. */
    public OptionalLong outputTokens() {
        return outputTokens == UNKNOWN_TOKENS ? OptionalLong.empty() : OptionalLong.of(outputTokens);
    }

    /** What this answer cost in US dollars, if it's known. */
    public OptionalDouble costUsd() {
        return Double.isNaN(costUsd) ? OptionalDouble.empty() : OptionalDouble.of(costUsd);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ModelResponse that
                && text.equals(that.text)
                && inputTokens == that.inputTokens
                && outputTokens == that.outputTokens
                && Double.compare(costUsd, that.costUsd) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(text, inputTokens, outputTokens, costUsd);
    }

    @Override
    public String toString() {
        StringBuilder s = new StringBuilder("ModelResponse[text=").append(text);
        if (inputTokens != UNKNOWN_TOKENS) {
            s.append(", inputTokens=").append(inputTokens).append(", outputTokens=").append(outputTokens);
        }
        if (!Double.isNaN(costUsd)) {
            s.append(", costUsd=").append(costUsd);
        }
        return s.append(']').toString();
    }
}

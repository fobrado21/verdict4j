package io.github.fobrado21.verdict4j;

import java.util.Objects;

/**
 * What a model charges, in US dollars per million tokens, the way providers list their prices.
 * Give it to a model with {@link Model#withPrice}.
 *
 * <p>verdict4j ships no price list: prices change, and a list inside a released jar would go stale
 * without anyone noticing. Copy them from your provider's pricing page. Every input token is
 * charged at the input price, so discounts for cached input aren't counted and the cost can come
 * out a little high.
 */
public final class Price {

    private final double usdPerMillionInputTokens;
    private final double usdPerMillionOutputTokens;

    private Price(double usdPerMillionInputTokens, double usdPerMillionOutputTokens) {
        this.usdPerMillionInputTokens = usdPerMillionInputTokens;
        this.usdPerMillionOutputTokens = usdPerMillionOutputTokens;
    }

    /**
     * @param input dollars per million tokens sent: the system prompt and the user message
     * @param output dollars per million tokens the model writes back
     */
    public static Price usdPerMillionTokens(double input, double output) {
        return new Price(checkRate(input, "input"), checkRate(output, "output"));
    }

    /** What a call with these token counts costs, in US dollars. */
    public double costUsd(long inputTokens, long outputTokens) {
        if (inputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException(
                    "token counts can't be negative, got " + inputTokens + " in and " + outputTokens + " out");
        }
        return (inputTokens * usdPerMillionInputTokens + outputTokens * usdPerMillionOutputTokens) / 1_000_000;
    }

    public double usdPerMillionInputTokens() {
        return usdPerMillionInputTokens;
    }

    public double usdPerMillionOutputTokens() {
        return usdPerMillionOutputTokens;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Price that
                && Double.compare(usdPerMillionInputTokens, that.usdPerMillionInputTokens) == 0
                && Double.compare(usdPerMillionOutputTokens, that.usdPerMillionOutputTokens) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(usdPerMillionInputTokens, usdPerMillionOutputTokens);
    }

    @Override
    public String toString() {
        return "Price[$" + usdPerMillionInputTokens + " in, $" + usdPerMillionOutputTokens + " out, per million tokens]";
    }

    private static double checkRate(double rate, String which) {
        if (!(rate >= 0) || Double.isInfinite(rate)) {
            throw new IllegalArgumentException("the " + which + " price must be a finite amount, 0 or more, got " + rate);
        }
        return rate;
    }
}

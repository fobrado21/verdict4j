package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalDouble;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

class ModelTypesTest {

    @Test
    void requestKeepsWhatItWasGiven() {
        ModelRequest request = ModelRequest.of("Answer briefly.", "Where is my order?");

        assertEquals("Answer briefly.", request.systemPrompt());
        assertEquals("Where is my order?", request.userMessage());
    }

    @Test
    void requestsWithTheSameContentAreEqual() {
        assertEquals(ModelRequest.of("s", "u"), ModelRequest.of("s", "u"));
        assertEquals(ModelRequest.of("s", "u").hashCode(), ModelRequest.of("s", "u").hashCode());
        assertNotEquals(ModelRequest.of("s", "u"), ModelRequest.of("s", "other"));
        assertNotEquals(ModelRequest.of("s", "u"), ModelRequest.of("other", "u"));
    }

    @Test
    void requestAllowsAnEmptySystemPromptButNotAMissingOne() {
        assertEquals("", ModelRequest.of("", "hi").systemPrompt());
        assertThrows(NullPointerException.class, () -> ModelRequest.of(null, "hi"));
        assertThrows(NullPointerException.class, () -> ModelRequest.of("", null));
    }

    @Test
    void responseKeepsItsText() {
        assertEquals("Order 1234 ships today.", ModelResponse.of("Order 1234 ships today.").text());
        assertEquals(ModelResponse.of("a"), ModelResponse.of("a"));
        assertNotEquals(ModelResponse.of("a"), ModelResponse.of("b"));
        assertThrows(NullPointerException.class, () -> ModelResponse.of(null));
    }

    // Unknown is not zero: a response without counts must never look free.
    @Test
    void aResponseWithoutCountsHasNoTokensAndNoCost() {
        ModelResponse response = ModelResponse.of("hi");

        assertEquals(OptionalLong.empty(), response.inputTokens());
        assertEquals(OptionalLong.empty(), response.outputTokens());
        assertEquals(OptionalDouble.empty(), response.costUsd());
    }

    @Test
    void aResponseKeepsTheTokensTheProviderCounted() {
        ModelResponse response = ModelResponse.of("hi", 120, 8);

        assertEquals("hi", response.text());
        assertEquals(OptionalLong.of(120), response.inputTokens());
        assertEquals(OptionalLong.of(8), response.outputTokens());
        assertEquals(ModelResponse.of("hi", 120, 8), response);
        assertEquals(ModelResponse.of("hi", 120, 8).hashCode(), response.hashCode());
        assertNotEquals(ModelResponse.of("hi"), response);
        assertNotEquals(ModelResponse.of("hi", 120, 9), response);
        assertThrows(IllegalArgumentException.class, () -> ModelResponse.of("hi", -1, 8));
        assertThrows(IllegalArgumentException.class, () -> ModelResponse.of("hi", 120, -1));
        assertThrows(NullPointerException.class, () -> ModelResponse.of(null, 1, 1));
    }

    @Test
    void aCostIsAddedToACopy() {
        ModelResponse response = ModelResponse.of("hi", 120, 8);
        ModelResponse priced = response.withCostUsd(0.0003);

        assertEquals(OptionalDouble.of(0.0003), priced.costUsd());
        assertEquals(OptionalDouble.empty(), response.costUsd(), "the original stays as it was");
        assertEquals("hi", priced.text());
        assertEquals(OptionalLong.of(120), priced.inputTokens());
        assertEquals(OptionalLong.of(8), priced.outputTokens());
        assertEquals(priced, response.withCostUsd(0.0003));
        assertNotEquals(response, priced);
        assertThrows(IllegalArgumentException.class, () -> response.withCostUsd(-0.01));
        assertThrows(IllegalArgumentException.class, () -> response.withCostUsd(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> response.withCostUsd(Double.POSITIVE_INFINITY));
    }

    @Test
    void aPriceTurnsTokensIntoDollars() {
        Price price = Price.usdPerMillionTokens(0.15, 0.60);

        assertEquals(1000 * 0.15 / 1e6 + 200 * 0.60 / 1e6, price.costUsd(1000, 200), 1e-18);
        assertEquals(0, price.costUsd(0, 0));
        assertEquals(0.15, price.usdPerMillionInputTokens());
        assertEquals(0.60, price.usdPerMillionOutputTokens());
        assertEquals(Price.usdPerMillionTokens(0.15, 0.60), price);
        assertEquals(Price.usdPerMillionTokens(0.15, 0.60).hashCode(), price.hashCode());
        assertNotEquals(Price.usdPerMillionTokens(0.15, 0.61), price);
        assertEquals(0, Price.usdPerMillionTokens(0, 0).costUsd(5000, 5000), "a local model is free");
    }

    @Test
    void aPriceRefusesWhatCantBeAPrice() {
        assertThrows(IllegalArgumentException.class, () -> Price.usdPerMillionTokens(-0.15, 0.60));
        assertThrows(IllegalArgumentException.class, () -> Price.usdPerMillionTokens(0.15, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> Price.usdPerMillionTokens(Double.POSITIVE_INFINITY, 0));
        Price price = Price.usdPerMillionTokens(0.15, 0.60);
        assertThrows(IllegalArgumentException.class, () -> price.costUsd(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> price.costUsd(0, -1));
    }

    @Test
    void aPricedModelWorksOutWhatEachAnswerCost() {
        Model model = request -> ModelResponse.of("answer", 1000, 200);

        ModelResponse response = model.withPrice(Price.usdPerMillionTokens(0.15, 0.60))
                .generate(ModelRequest.of("s", "u"));

        assertEquals(1000 * 0.15 / 1e6 + 200 * 0.60 / 1e6, response.costUsd().getAsDouble(), 1e-18);
        assertEquals("answer", response.text());
        assertEquals(OptionalLong.of(1000), response.inputTokens());
        assertEquals(OptionalLong.of(200), response.outputTokens());
    }

    // Without counts there's nothing to price: the cost stays unknown rather than becoming 0.
    @Test
    void aPricedModelLeavesTheCostUnknownWithoutTokens() {
        Model model = request -> ModelResponse.of("answer");

        ModelResponse response = model.withPrice(Price.usdPerMillionTokens(0.15, 0.60))
                .generate(ModelRequest.of("s", "u"));

        assertEquals(OptionalDouble.empty(), response.costUsd());
        assertEquals("answer", response.text());
    }

    // The price you give is the one you mean, even over a figure the provider reported, and the
    // last one given wins.
    @Test
    void theLastPriceGivenWins() {
        Model model = request -> ModelResponse.of("answer", 1_000_000, 0).withCostUsd(9.99);
        ModelRequest request = ModelRequest.of("s", "u");

        assertEquals(0.15, model.withPrice(Price.usdPerMillionTokens(0.15, 0)).generate(request)
                .costUsd().getAsDouble(), 1e-12);
        assertEquals(2.0, model.withPrice(Price.usdPerMillionTokens(0.15, 0)).withPrice(Price.usdPerMillionTokens(2, 0))
                .generate(request).costUsd().getAsDouble(), 1e-12);
    }

    @Test
    void aPricedModelSaysWhatItWrapsAndRefusesNoPrice() {
        Model model = new Model() {
            @Override
            public ModelResponse generate(ModelRequest request) {
                return ModelResponse.of("answer");
            }

            @Override
            public String toString() {
                return "LocalModel";
            }
        };

        String described = model.withPrice(Price.usdPerMillionTokens(0.15, 0.60)).toString();

        assertTrue(described.startsWith("LocalModel"), described);
        assertTrue(described.contains("0.15") && described.contains("0.6"), described);
        assertThrows(NullPointerException.class, () -> model.withPrice(null));
    }

    @Test
    void aPricedModelReportsAModelThatAnsweredNothing() {
        Model broken = request -> null;

        NullPointerException e = assertThrows(NullPointerException.class,
                () -> broken.withPrice(Price.usdPerMillionTokens(0.15, 0.60)).generate(ModelRequest.of("s", "u")));
        assertTrue(e.getMessage().contains("returned no response"), e.getMessage());
    }
}

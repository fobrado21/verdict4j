package com.example.support;

import io.github.fobrado21.verdict4j.Model;
import io.github.fobrado21.verdict4j.ModelRequest;
import io.github.fobrado21.verdict4j.Price;
import io.github.fobrado21.verdict4j.fake.FakeModel;

/**
 * Stand-ins for real models, so the sample runs without an API key or any cost. Each one answers
 * right at a set rate, and that rate depends on the prompt the way a real model's might. They count
 * about one token per four characters and carry made-up prices, so the summaries show what each
 * change would cost. To compare for real, return a real {@link Model} instead, with your provider's
 * prices; see README.md.
 */
final class StandInModels {

    /** Dollars per million tokens in and out for the model in use today. Made up. */
    private static final Price LARGE_MODEL = Price.usdPerMillionTokens(2.00, 8.00);

    /** A tenth of that, for the smaller model the switch tries. Made up too. */
    private static final Price SMALL_MODEL = Price.usdPerMillionTokens(0.20, 0.80);

    private StandInModels() {}

    /** Repeats the order number in 6 answers out of 10, or 19 out of 20 when the prompt asks it to. */
    static Model supportAssistant() {
        return FakeModel.of(1,
                request -> request.systemPrompt().contains("Always repeat the order number") ? 0.95 : 0.6,
                request -> "Order " + orderNumber(request) + " left our warehouse yesterday and should arrive in two days.",
                request -> "Your order left our warehouse yesterday and should arrive in two days.").withPrice(LARGE_MODEL);
    }

    /** Wraps its JSON in a markdown code block 4 times in 10, or once in 20 when told not to. */
    static Model jsonAssistant() {
        return FakeModel.of(2,
                request -> request.systemPrompt().contains("no code fences") ? 0.95 : 0.6,
                StandInModels::json,
                request -> "```json\n" + json(request) + "\n```").withPrice(LARGE_MODEL);
    }

    /** A large model that repeats the order number 93 times in 100. */
    static Model largeModel() {
        return FakeModel.of(9, request -> 0.93,
                request -> "Order " + orderNumber(request) + " is on its way.",
                request -> "Your order is on its way.").withPrice(LARGE_MODEL);
    }

    /** A smaller, cheaper model that does it 91 times in 100. */
    static Model smallModel() {
        return FakeModel.of(10, request -> 0.91,
                request -> "Order " + orderNumber(request) + " is on its way.",
                request -> "Your order is on its way.").withPrice(SMALL_MODEL);
    }

    private static String orderNumber(ModelRequest request) {
        return request.userMessage().replaceAll("\\D", "");
    }

    private static String json(ModelRequest request) {
        return "{\"orderNumber\": \"" + orderNumber(request) + "\", \"reply\": \"It left our warehouse yesterday.\"}";
    }
}

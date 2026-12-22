package io.github.fobrado21.verdict4j.langchain4j;

import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import io.github.fobrado21.verdict4j.Price;
import java.util.Objects;

/**
 * Measures the model calls of a LangChain4j app during verdict4j comparisons: how long each took,
 * its tokens, and with a price its cost, so the summary compares them as it does for a
 * {@code PromptUnderTest}. Outside a comparison the model works as it always does.
 *
 * <p>A {@link #listener()} on the model does the measuring, as LangChain4j's own observability
 * does: give it to the model's builder, and the model keeps its class.
 *
 * <pre>
 * ChatModel model = OllamaChatModel.builder()
 *         ...
 *         .listeners(List.of(MeteredChatModels.listener()))
 *         .build();
 * </pre>
 *
 * <p>Only models with the listener are measured: a call to one without it isn't seen at all, and
 * its run looks cheaper. Give it to every model the app's calls go through, such as a second model
 * for a router or a summary.
 *
 * <p>LangChain4j's Spring Boot starters give a listener bean to the models they build:
 *
 * <pre>
 * &#64;Bean
 * ChatModelListener verdict4j() {
 *     return MeteredChatModels.listener();
 * }
 * </pre>
 *
 * <p>A streaming model with tools also needs {@link #of(StreamingChatModel)}, around the model given
 * to {@code AiServices}: the tool loop makes its next call from the model's callback thread, which
 * belongs to no run until this binds it. Without it, that call could belong to any run going on, so
 * every one of them reads as "not measured".
 *
 * <p>Prices are in dollars per million tokens, as on the provider's pricing page. Without one the
 * summary shows tokens and latency, and no cost.
 */
public final class MeteredChatModels {

    private MeteredChatModels() {}

    /** A listener that measures every call of the models it's given to: tokens and latency, no cost. */
    public static ChatModelListener listener() {
        return new MeteringListener(null);
    }

    /** A listener that measures every call of the models it's given to, with their cost at {@code price}. */
    public static ChatModelListener listener(Price price) {
        return new MeteringListener(Objects.requireNonNull(price, "price"));
    }

    /**
     * {@code model}, with each call's callbacks run in the run the call was made in, so a call made
     * from one counts for it. Its calls are measured by the model's {@link #listener()}, or here when
     * it has none: tokens and latency, no cost.
     *
     * <p>The result is a {@link StreamingChatModel}, not the provider's class.
     */
    public static StreamingChatModel of(StreamingChatModel model) {
        return BoundStreamingChatModel.bind(Objects.requireNonNull(model, "model"), null);
    }

    /**
     * {@code model}, as {@link #of(StreamingChatModel)}, with the cost of the calls measured here at
     * {@code price}. A {@link #listener(Price)} on the model measures with its own price instead.
     */
    public static StreamingChatModel of(StreamingChatModel model, Price price) {
        return BoundStreamingChatModel.bind(Objects.requireNonNull(model, "model"),
                Objects.requireNonNull(price, "price"));
    }
}

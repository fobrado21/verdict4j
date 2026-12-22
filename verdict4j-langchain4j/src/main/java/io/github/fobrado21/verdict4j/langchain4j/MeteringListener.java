package io.github.fobrado21.verdict4j.langchain4j;

import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import io.github.fobrado21.verdict4j.Price;
import io.github.fobrado21.verdict4j.internal.Calls;
import java.util.List;
import java.util.Map;

/**
 * Records each model call made during a comparison's run into that run, as LangChain4j tells its
 * listeners about it: the request on the calling thread, then the response or the error on whatever
 * thread the model answered on, before the app's own callback.
 */
final class MeteringListener implements ChatModelListener {

    /**
     * The attribute a call's start is kept under, in the map LangChain4j gives every listener of one
     * call: an object only this class has, so nothing another listener puts there is taken for it.
     */
    private static final Object STARTED = new Object();

    /** In place of a start: a call made on a thread no run is bound to. */
    private static final Object UNATTRIBUTED = new Object();

    private final Price price;

    /** @param price what the model's tokens cost, or null when nobody said */
    MeteringListener(Price price) {
        this.price = price;
    }

    /** Whether one of these listens to {@code listeners}' model, so it isn't measured twice. */
    static boolean among(List<?> listeners) {
        if (listeners != null) {
            for (Object listener : listeners) {
                if (listener instanceof MeteringListener) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public void onRequest(ChatModelRequestContext context) {
        Map<Object, Object> attributes = context.attributes();
        if (attributes.containsKey(STARTED)) {
            // Two of these on one model: the first measures the call.
            return;
        }
        Calls.Run run = Calls.current();
        if (run == null) {
            // Not on a run's thread. Outside a comparison that's just the app; inside one, this call
            // could belong to any run, and leaving it out would make that run look cheaper.
            Calls.unattributed();
            attributes.put(STARTED, UNATTRIBUTED);
            return;
        }
        // Started before it's kept: should keeping it fail, the run ends with the call still going,
        // which reads as not measured rather than cheaper.
        attributes.put(STARTED, run.start());
    }

    @Override
    public void onResponse(ChatModelResponseContext context) {
        if (context.attributes().get(STARTED) instanceof Calls.Call call) {
            Long[] tokens = tokens(context.chatResponse());
            Double cost = tokens == null || price == null ? null : price.costUsd(tokens[0], tokens[1]);
            call.end(tokens == null ? null : tokens[0], tokens == null ? null : tokens[1], cost);
        }
    }

    @Override
    public void onError(ChatModelErrorContext context) {
        // The time was spent and nothing says what it cost; the app may catch this and go on.
        if (context.attributes().get(STARTED) instanceof Calls.Call call) {
            call.endUnmeasured();
        }
    }

    /**
     * The response's input and output tokens, or null when it didn't give both. LangChain4j passes on
     * the provider's counts as they came, null when the provider sent none.
     */
    static Long[] tokens(ChatResponse response) {
        TokenUsage usage = response == null ? null : response.tokenUsage();
        if (usage == null) {
            return null;
        }
        Integer input = usage.inputTokenCount();
        Integer output = usage.outputTokenCount();
        if (input == null || output == null || input < 0 || output < 0) {
            return null;
        }
        return new Long[] {(long) input, (long) output};
    }
}

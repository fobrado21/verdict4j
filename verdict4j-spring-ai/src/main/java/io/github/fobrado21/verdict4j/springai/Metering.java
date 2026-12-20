package io.github.fobrado21.verdict4j.springai;

import io.github.fobrado21.verdict4j.Price;
import io.github.fobrado21.verdict4j.internal.Calls;
import java.lang.reflect.Method;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.aop.framework.Advised;

/**
 * Records each model call made during a comparison's run into that run: its time, its tokens and,
 * with a price, its cost.
 */
final class Metering implements MethodInterceptor {

    private final Price price;

    /** @param price what the model's tokens cost, or null when nobody said */
    Metering(Price price) {
        this.price = price;
    }

    /** Whether {@code model} is already measured, so it isn't measured twice. */
    static boolean on(Object model) {
        if (model instanceof Advised advised) {
            for (org.springframework.aop.Advisor advisor : advised.getAdvisors()) {
                if (advisor.getAdvice() instanceof Metering) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        Method method = invocation.getMethod();
        boolean modelCall = method.getName().equals("call") || method.getName().equals("stream");
        if (!modelCall) {
            return invocation.proceed();
        }
        Calls.Run run = Calls.current();
        boolean promptCall = method.getName().equals("call") && method.getParameterCount() == 1
                && method.getParameterTypes()[0] == Prompt.class;
        if (run == null) {
            // Not on a run's thread. Outside a comparison that's just the app; inside one, this call
            // could belong to any run, and leaving it out would make that run look cheaper.
            Calls.unattributed();
            return invocation.proceed();
        }
        if (!promptCall) {
            // call(String) and the like go on to call(Prompt) inside the model, past this proxy, and a
            // stream's usage isn't read yet: the run can't say what this cost.
            run.recordUnmeasured();
            return invocation.proceed();
        }
        long start = Calls.now();
        Object result;
        try {
            result = invocation.proceed();
        } catch (Throwable e) {
            // The time was spent and nothing says what it cost; the app may catch this and go on.
            run.recordUnmeasured();
            throw e;
        }
        long nanos = Calls.now() - start;
        Long[] tokens = tokens((ChatResponse) result);
        Double cost = tokens == null || price == null ? null : price.costUsd(tokens[0], tokens[1]);
        run.record(nanos, tokens == null ? null : tokens[0], tokens == null ? null : tokens[1], cost);
        return result;
    }

    /**
     * The response's input and output tokens, or null when it didn't say. Spring AI reports a missing
     * count as 0 ({@code EmptyUsage}, and {@code DefaultUsage} turns null into 0), and a real call
     * always reads at least one token, so 0 input tokens means unknown, never free.
     */
    static Long[] tokens(ChatResponse response) {
        ChatResponseMetadata metadata = response == null ? null : response.getMetadata();
        Usage usage = metadata == null ? null : metadata.getUsage();
        if (usage == null || usage instanceof EmptyUsage) {
            return null;
        }
        Integer input = usage.getPromptTokens();
        Integer output = usage.getCompletionTokens();
        if (input == null || output == null || input <= 0 || output < 0) {
            return null;
        }
        return new Long[] {(long) input, (long) output};
    }
}

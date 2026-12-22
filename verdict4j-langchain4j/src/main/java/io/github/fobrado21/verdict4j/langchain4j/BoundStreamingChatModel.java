package io.github.fobrado21.verdict4j.langchain4j;

import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.github.fobrado21.verdict4j.Price;
import io.github.fobrado21.verdict4j.internal.Calls;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * A streaming model that hands each call's callbacks to the app bound to the run the call was made
 * in, so a call made from a callback, as a tool loop makes its next one, counts for that run. It
 * measures the call itself only when no {@link MeteringListener} on the model does.
 *
 * <p>A dynamic proxy, for the model and for the handler: every method passes through, also those a
 * later LangChain4j adds, such as 1.x's later callbacks for thinking and tool calls, which a class
 * written against the oldest version we support would drop.
 */
final class BoundStreamingChatModel implements InvocationHandler {

    private final StreamingChatModel model;
    private final Price price;

    private BoundStreamingChatModel(StreamingChatModel model, Price price) {
        this.model = model;
        this.price = price;
    }

    static StreamingChatModel bind(StreamingChatModel model, Price price) {
        if (Proxy.isProxyClass(model.getClass()) && Proxy.getInvocationHandler(model) instanceof BoundStreamingChatModel) {
            return model;
        }
        return (StreamingChatModel) Proxy.newProxyInstance(StreamingChatModel.class.getClassLoader(),
                new Class<?>[] {StreamingChatModel.class}, new BoundStreamingChatModel(model, price));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if (method.getDeclaringClass() == Object.class) {
            return objectMethod(proxy, method, args, model);
        }
        int handlerAt = handlerAt(method, args);
        if (handlerAt < 0) {
            if (unseenCall(method)) {
                Calls.Run run = Calls.current();
                if (run == null) {
                    Calls.unattributed();
                } else {
                    run.recordUnmeasured();
                }
            }
            return forward(model, method, args);
        }
        // doChat is where a model answers; it tells no listener, the entry points around it do.
        boolean measure = method.getName().equals("doChat") || !MeteringListener.among(model.listeners());
        Calls.Run run = Calls.current();
        if (run == null) {
            if (measure) {
                Calls.unattributed();
            }
            return forward(model, method, args);
        }
        Calls.Call call = measure ? run.start() : null;
        Object[] bound = args.clone();
        bound[handlerAt] = Handler.bind((StreamingChatResponseHandler) args[handlerAt], run, call, price);
        try {
            return forward(model, method, bound);
        } catch (Throwable e) {
            if (call != null) {
                call.endUnmeasured();
            }
            throw e;
        }
    }

    // Where the call's handler is, or -1 when it has none.
    private static int handlerAt(Method method, Object[] args) {
        Class<?>[] types = method.getParameterTypes();
        for (int i = 0; i < types.length; i++) {
            if (types[i] == StreamingChatResponseHandler.class && args[i] != null) {
                return i;
            }
        }
        return -1;
    }

    /**
     * A model call that gives no handler to bind, such as a later LangChain4j's publisher: no
     * listener hears of its {@code doChat}, and without one on the model nothing does.
     */
    private boolean unseenCall(Method method) {
        String name = method.getName();
        return name.equals("doChat") || (name.equals("chat") && !MeteringListener.among(model.listeners()));
    }

    static Object objectMethod(Object proxy, Method method, Object[] args, Object target) {
        return switch (method.getName()) {
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            default -> target.toString();
        };
    }

    static Object forward(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /**
     * The app's handler, each callback run with the call's run bound, and, when the call is measured
     * here, its end recorded before the app hears of it: the app may end the run on that callback,
     * and a run that has ended ignores what it's told.
     */
    static final class Handler implements InvocationHandler {

        private final StreamingChatResponseHandler handler;
        private final Calls.Run run;
        private final Calls.Call call;
        private final Price price;

        private Handler(StreamingChatResponseHandler handler, Calls.Run run, Calls.Call call, Price price) {
            this.handler = handler;
            this.run = run;
            this.call = call;
            this.price = price;
        }

        static StreamingChatResponseHandler bind(StreamingChatResponseHandler handler, Calls.Run run, Calls.Call call,
                Price price) {
            return (StreamingChatResponseHandler) Proxy.newProxyInstance(
                    StreamingChatResponseHandler.class.getClassLoader(),
                    new Class<?>[] {StreamingChatResponseHandler.class}, new Handler(handler, run, call, price));
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                return objectMethod(proxy, method, args, handler);
            }
            if (call != null && args != null && args.length == 1) {
                if (method.getName().equals("onCompleteResponse") && args[0] instanceof ChatResponse response) {
                    Long[] tokens = MeteringListener.tokens(response);
                    Double cost = tokens == null || price == null ? null : price.costUsd(tokens[0], tokens[1]);
                    call.end(tokens == null ? null : tokens[0], tokens == null ? null : tokens[1], cost);
                } else if (method.getName().equals("onError")) {
                    call.endUnmeasured();
                }
            }
            Object[] result = new Object[1];
            Throwable[] thrown = new Throwable[1];
            run.bind(() -> {
                try {
                    result[0] = forward(handler, method, args);
                } catch (Throwable e) {
                    thrown[0] = e;
                }
            });
            if (thrown[0] != null) {
                throw thrown[0];
            }
            return result[0];
        }
    }
}

package io.github.fobrado21.verdict4j.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.time.Duration;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * A stand-in for the OpenAI API on localhost, so tests use the real SDK without the network. It
 * records every request and answers with whatever {@code reply} returns for it.
 */
final class LocalOpenAiServer implements AutoCloseable {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** What the server sends back: a status, a body, and an optional retry-after-ms header. */
    record Reply(int status, String body, String retryAfterMs) {
        static Reply content(String content) {
            return completion(content == null ? "null" : quote(content), "null");
        }

        static Reply refusal(String refusal) {
            return completion("null", quote(refusal));
        }

        static Reply error(int status) {
            return new Reply(status, "{\"error\": {\"message\": \"try again\", \"type\": \"server_error\"}}", null);
        }

        /** The least a compatible server might send: no refusal, logprobs, usage or created time. */
        static Reply minimal(String content) {
            return new Reply(200, """
                    {"id": "1", "object": "chat.completion", "model": "local",
                     "choices": [{"index": 0, "finish_reason": "stop", "message": {"role": "assistant", "content": %s}}]}
                    """.formatted(quote(content)), null);
        }

        static Reply rateLimited() {
            return new Reply(429, "{\"error\": {\"message\": \"slow down\", \"type\": \"rate_limit\"}}", "10");
        }

        /** A full reply with your own usage object, or none when {@code usage} is null. */
        static Reply withUsage(String content, String usage) {
            return completion(quote(content), "null", usage);
        }

        private static Reply completion(String content, String refusal) {
            return completion(content, refusal, "{\"prompt_tokens\": 10, \"completion_tokens\": 5, \"total_tokens\": 15}");
        }

        private static Reply completion(String content, String refusal, String usage) {
            return new Reply(200, """
                    {"id": "chatcmpl-1", "object": "chat.completion", "created": 1, "model": "test-model",
                     "choices": [{"index": 0, "finish_reason": "stop", "logprobs": null,
                                  "message": {"role": "assistant", "content": %s, "refusal": %s}}]%s}
                    """.formatted(content, refusal, usage == null ? "" : ", \"usage\": " + usage), null);
        }

        private static String quote(String text) {
            try {
                return JSON.writeValueAsString(text);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    /** One request the server received. */
    record Request(String path, String authorization, JsonNode body) {}

    private final HttpServer server;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final Function<Request, Duration> delay;
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicInteger peakInFlight = new AtomicInteger();

    LocalOpenAiServer(Function<Request, Reply> reply) {
        this(reply, Duration.ZERO);
    }

    /** Waits {@code delay} before each reply, so calls that run in parallel really overlap. */
    LocalOpenAiServer(Function<Request, Reply> reply, Duration delay) {
        this(reply, request -> delay);
    }

    /** Waits as long as {@code delay} says for each request before replying. */
    LocalOpenAiServer(Function<Request, Reply> reply, Function<Request, Duration> delay) {
        this.delay = delay;
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", exchange -> handle(exchange, reply));
        // Serves several requests at once, as a real server does, so parallel calls really overlap.
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();
    }

    /** A client pointed at this server, with the SDK's retries turned off unless asked for. */
    OpenAIClient client(int maxRetries) {
        return OpenAIOkHttpClient.builder()
                .baseUrl("http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort() + "/v1")
                .apiKey("test-key")
                .maxRetries(maxRetries)
                .build();
    }

    List<Request> requests() {
        return requests;
    }

    /** The most requests this server was handling at the same moment. */
    int peakInFlight() {
        return peakInFlight.get();
    }

    @Override
    public void close() {
        server.stop(0);
        ((ExecutorService) server.getExecutor()).shutdownNow();
    }

    private void handle(HttpExchange exchange, Function<Request, Reply> reply) throws IOException {
        peakInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
        try {
            byte[] body = exchange.getRequestBody().readAllBytes();
            Request request = new Request(exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"), JSON.readTree(body));
            Duration wait = delay.apply(request);
            if (!wait.isZero()) {
                Thread.sleep(wait.toMillis());
            }
            requests.add(request);
            Reply answer = reply.apply(request);
            byte[] bytes = answer.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            if (answer.retryAfterMs() != null) {
                exchange.getResponseHeaders().add("retry-after-ms", answer.retryAfterMs());
            }
            exchange.sendResponseHeaders(answer.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            inFlight.decrementAndGet();
            exchange.close();
        }
    }
}

package io.github.fobrado21.verdict4j.openai;

import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionMessage;
import com.openai.models.completions.CompletionUsage;
import io.github.fobrado21.verdict4j.Model;
import io.github.fobrado21.verdict4j.ModelRequest;
import io.github.fobrado21.verdict4j.ModelResponse;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * A {@link Model} on the official OpenAI Java SDK, through the Chat Completions API. That's also
 * the API OpenAI-compatible servers speak (Ollama, LM Studio, vLLM and others), so the same class
 * reaches local models: set {@code OPENAI_BASE_URL}.
 *
 * <pre>
 * Model model = OpenAiModel.fromEnv("your-model");                  // reads OPENAI_API_KEY
 * Model cooler = model.withSettings(params -&gt; params.temperature(0.2));
 * </pre>
 *
 * <p>Retries are the SDK's: by default 2, with backoff, on timeouts, connection errors and HTTP
 * 408, 409, 429 and 5xx. A call that still fails stops the comparison, so for long runs give the
 * client more: {@code OpenAiModel.of(OpenAIOkHttpClient.builder().fromEnv().maxRetries(5).build(), "your-model")}.
 *
 * <p>Immutable and thread-safe, as the SDK's client is.
 */
public final class OpenAiModel implements Model {

    private final OpenAIClient client;
    private final String model;
    private final Consumer<ChatCompletionCreateParams.Builder> settings;

    private OpenAiModel(OpenAIClient client, String model, Consumer<ChatCompletionCreateParams.Builder> settings) {
        this.client = client;
        this.model = model;
        this.settings = settings;
    }

    /**
     * A model on a client configured from the environment: {@code OPENAI_API_KEY}, and
     * {@code OPENAI_BASE_URL} for another server.
     */
    public static OpenAiModel fromEnv(String model) {
        return of(OpenAIOkHttpClient.fromEnv(), model);
    }

    /** A model on a client you configured yourself: its base URL, timeouts, retries and so on. */
    public static OpenAiModel of(OpenAIClient client, String model) {
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(model, "model");
        if (model.isBlank()) {
            throw new IllegalArgumentException("model can't be blank");
        }
        return new OpenAiModel(client, model, params -> { });
    }

    /**
     * A copy that applies {@code settings} to every request, after the messages and the model are
     * set: temperature, seed, a token limit, reasoning effort, anything the SDK's builder offers.
     * Settings stack.
     */
    public OpenAiModel withSettings(Consumer<ChatCompletionCreateParams.Builder> settings) {
        Objects.requireNonNull(settings, "settings");
        return new OpenAiModel(client, model, this.settings.andThen(settings));
    }

    @Override
    public ModelResponse generate(ModelRequest request) {
        ChatCompletionCreateParams.Builder params = ChatCompletionCreateParams.builder().model(model);
        if (!request.systemPrompt().isEmpty()) {
            params.addSystemMessage(request.systemPrompt());
        }
        params.addUserMessage(request.userMessage());
        settings.accept(params);
        ChatCompletion completion = client.chat().completions().create(params.build());
        return response(text(completion), completion);
    }

    // Compatible servers may leave usage out, or send only part of it: then the counts stay
    // unknown, never 0. promptTokens() turned from long into Optional in SDK 5.0, so this reads the
    // raw fields, whose signatures are the same in 3.x, 4.x and 5.x.
    private static ModelResponse response(String text, ChatCompletion completion) {
        Optional<CompletionUsage> usage = completion._usage().asKnown();
        Optional<Long> input = usage.flatMap(u -> u._promptTokens().asKnown());
        Optional<Long> output = usage.flatMap(u -> u._completionTokens().asKnown());
        return input.isPresent() && output.isPresent()
                ? ModelResponse.of(text, input.get(), output.get())
                : ModelResponse.of(text);
    }

    // A refusal is how the model answered, so it becomes the answer and checks fail it. No message
    // at all means the call didn't really work, so it stops the comparison.
    //
    // The raw _choices() and _message() accessors have the same signature in SDK 3.x, 4.x and 5.x,
    // unlike choices() and message(), so this jar also runs on a project's older SDK.
    private String text(ChatCompletion completion) {
        ChatCompletionMessage message = completion._choices().asKnown()
                .flatMap(choices -> choices.stream().findFirst())
                .flatMap(choice -> choice._message().asKnown())
                .orElseThrow(() -> new IllegalStateException("the response from " + model + " had no message"));
        return message.content().or(message::refusal).orElse("");
    }

    @Override
    public String toString() {
        return "OpenAiModel[" + model + "]";
    }
}

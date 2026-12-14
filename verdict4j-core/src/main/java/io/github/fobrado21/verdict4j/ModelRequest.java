package io.github.fobrado21.verdict4j;

import java.util.Objects;

/**
 * What gets sent to a {@link Model}: a system prompt and one user message.
 *
 * <p>Created through {@link #of} rather than a constructor, so fields can be added later without
 * breaking code that already uses it.
 */
public final class ModelRequest {

    private final String systemPrompt;
    private final String userMessage;

    private ModelRequest(String systemPrompt, String userMessage) {
        this.systemPrompt = systemPrompt;
        this.userMessage = userMessage;
    }

    /**
     * @param systemPrompt instructions for the model, empty if there are none
     * @param userMessage the input for this case
     */
    public static ModelRequest of(String systemPrompt, String userMessage) {
        return new ModelRequest(
                Objects.requireNonNull(systemPrompt, "systemPrompt"),
                Objects.requireNonNull(userMessage, "userMessage"));
    }

    public String systemPrompt() {
        return systemPrompt;
    }

    public String userMessage() {
        return userMessage;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ModelRequest that
                && systemPrompt.equals(that.systemPrompt)
                && userMessage.equals(that.userMessage);
    }

    @Override
    public int hashCode() {
        return Objects.hash(systemPrompt, userMessage);
    }

    @Override
    public String toString() {
        return "ModelRequest[systemPrompt=" + systemPrompt + ", userMessage=" + userMessage + "]";
    }
}

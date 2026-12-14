package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
}

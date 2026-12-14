package io.github.fobrado21.verdict4j;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CaseFileTest {

    @Test
    void readsEachLineAsACase() {
        List<Case> cases = read("""
                {"id": "order-1", "input": "Where is order 1234?", "expected": {"orderNumber": "1234"}}
                {"id": "order-2", "input": "Cancel order 5678", "expected": {"orderNumber": "5678", "action": "cancel"}}
                """);

        assertEquals(2, cases.size());
        assertEquals("order-1", cases.get(0).id());
        assertEquals("Where is order 1234?", cases.get(0).input());
        assertEquals("1234", cases.get(0).expected("orderNumber"));
        assertEquals(Map.of("orderNumber", "5678", "action", "cancel"), cases.get(1).expected());
    }

    @Test
    void expectedIsOptional() {
        Case only = read("{\"id\": \"a\", \"input\": \"hi\"}").get(0);

        assertTrue(only.expected().isEmpty());
    }

    // Checks decide later how to compare numbers; the file keeps exactly what was written.
    @Test
    void keepsNumbersAndBooleansAsWritten() {
        Case only = read("""
                {"id": "a", "input": "x", "expected": {"qty": 3, "price": 3.50, "big": 12345678901234567890, "sci": 1e3, "ok": true, "no": false}}
                """).get(0);

        assertEquals("3", only.expected("qty"));
        assertEquals("3.50", only.expected("price"));
        assertEquals("12345678901234567890", only.expected("big"));
        assertEquals("1e3", only.expected("sci"));
        assertEquals("true", only.expected("ok"));
        assertEquals("false", only.expected("no"));
    }

    @Test
    void decodesEscapesAndNonAsciiText() {
        Case only = read("""
                {"id": "café-☕", "input": "Say \\"hola\\"\\nthen wave 👋 \\u00e9"}
                """).get(0);

        assertEquals("café-☕", only.id());
        assertEquals("Say \"hola\"\nthen wave 👋 é", only.input());
    }

    @Test
    void acceptsWindowsLineEndingsABomAndNoFinalNewline() {
        byte[] content = bytes(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF},
                "{\"id\": \"a\", \"input\": \"x\"}\r\n{\"id\": \"b\", \"input\": \"y\"}".getBytes(UTF_8));

        List<Case> cases = read(content);

        assertEquals(List.of("a", "b"), cases.stream().map(Case::id).toList());
        assertEquals("y", cases.get(1).input());
    }

    @Test
    void skipsBlankLinesButStillCountsThem() {
        String message = failure("""
                {"id": "a", "input": "x"}

                \t
                {"id": "b"}
                """);

        assertTrue(message.startsWith("cases.jsonl line 4: "), message);
    }

    @Test
    void rejectsBytesThatAreNotUtf8() {
        byte[] content = bytes("{\"id\": \"a\", \"input\": \"x\"}\n{\"id\": \"b\", \"input\": \"".getBytes(UTF_8),
                new byte[] {(byte) 0xC3, (byte) 0x28}, "\"}\n".getBytes(UTF_8));

        String message = assertThrows(IllegalArgumentException.class, () -> read(content)).getMessage();

        assertTrue(message.startsWith("cases.jsonl line 2: ") && message.contains("UTF-8"), message);
    }

    @Test
    void reportsBrokenJsonWithLineAndColumn() {
        String message = failure("""
                {"id": "a", "input": "x"}
                {"id": "b", "input": }
                """);

        assertTrue(message.startsWith("cases.jsonl line 2, column "), message);
    }

    @Test
    void keepsJacksonsLocationNoiseOutOfMessages() {
        String message = failure("{\"id\": \"a\", \"input\": \"x\"]");

        assertEquals("cases.jsonl line 1, column 25: Unexpected close marker ']': expected '}' "
                + "(for Object starting at column 1)", message);
    }

    // The usual mistake with JSON Lines: one case pretty-printed over several lines.
    @Test
    void explainsThatACaseMustFitOnOneLine() {
        assertEquals("cases.jsonl line 1: the line ends before the JSON object does; each case must fit on one line",
                failure("""
                {
                  "id": "a",
                  "input": "x"
                }
                """));
    }

    @ParameterizedTest
    @ValueSource(strings = {"[\"a\"]", "\"just text\"", "42", "null"})
    void rejectsLinesThatAreNotObjects(String line) {
        assertEquals("cases.jsonl line 1: each line must be one JSON object", failure(line));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"id\": \"a\", \"input\": \"x\"} thanks!",
        "{\"id\": \"a\", \"input\": \"x\"}{}",
        "{\"id\": \"a\", \"input\": \"x\"} {\"id\": \"b\", \"input\": \"y\"}"})
    void rejectsAnythingAfterTheObject(String line) {
        assertTrue(failure(line).startsWith("cases.jsonl line 1"), failure(line));
    }

    @Test
    void rejectsDeepNestingWithoutBlowingTheStack() {
        String deep = "[".repeat(100_000);

        assertTrue(failure(deep).startsWith("cases.jsonl line 1"));
        assertTrue(failure("{\"id\": \"a\", \"input\": \"x\", \"expected\": {\"k\": " + deep).startsWith("cases.jsonl line 1"));
        assertTrue(failure("{\"id\": \"a\", \"input\": \"x\"} " + deep).startsWith("cases.jsonl line 1"));
    }

    @Test
    void requiresAnIdAndAnInput() {
        assertEquals("cases.jsonl line 1: missing \"id\"", failure("{\"input\": \"x\"}"));
        assertEquals("cases.jsonl line 1: missing \"input\"", failure("{\"id\": \"a\"}"));
        assertEquals("cases.jsonl line 1: \"id\" can't be empty", failure("{\"id\": \"\", \"input\": \"x\"}"));
    }

    @Test
    void anEmptyInputIsAllowed() {
        assertEquals("", read("{\"id\": \"a\", \"input\": \"\"}").get(0).input());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "true", "null", "[\"x\"]", "{\"text\": \"x\"}"})
    void idAndInputMustBeStrings(String value) {
        assertEquals("cases.jsonl line 1: \"id\" must be a string",
                failure("{\"id\": " + value + ", \"input\": \"x\"}"));
        assertEquals("cases.jsonl line 1: \"input\" must be a string",
                failure("{\"id\": \"a\", \"input\": " + value + "}"));
    }

    // A misspelt "expected" would otherwise load fine and check nothing.
    @Test
    void rejectsUnknownKeys() {
        assertEquals("cases.jsonl line 1: unknown key \"expcted\"; a case has id, input and expected",
                failure("{\"id\": \"a\", \"input\": \"x\", \"expcted\": {}}"));
    }

    @Test
    void rejectsTheSameKeyTwice() {
        String message = failure("{\"id\": \"a\", \"id\": \"b\", \"input\": \"x\"}");

        assertTrue(message.startsWith("cases.jsonl line 1, column ") && message.contains("id"), message);
    }

    @Test
    void rejectsTheSameIdTwice() {
        assertEquals("cases.jsonl line 3: duplicate id \"a\", first used on line 1", failure("""
                {"id": "a", "input": "x"}
                {"id": "b", "input": "y"}
                {"id": "a", "input": "z"}
                """));
    }

    @Test
    void expectedMustBeAnObject() {
        assertEquals("cases.jsonl line 1: \"expected\" must be an object",
                failure("{\"id\": \"a\", \"input\": \"x\", \"expected\": [\"1234\"]}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[1]", "{\"a\": 1}"})
    void expectedValuesMustBeStringsNumbersOrBooleans(String value) {
        assertEquals("cases.jsonl line 1: expected \"k\" must be a string, number or boolean",
                failure("{\"id\": \"a\", \"input\": \"x\", \"expected\": {\"k\": " + value + "}}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\n\n", "  \n\t\n"})
    void rejectsAFileWithNoCases(String content) {
        assertEquals("cases.jsonl has no cases", failure(content));
    }

    private static List<Case> read(String content) {
        return read(content.getBytes(UTF_8));
    }

    private static List<Case> read(byte[] content) {
        return CaseFile.read(new ByteArrayInputStream(content), "cases.jsonl");
    }

    private static String failure(String content) {
        return assertThrows(IllegalArgumentException.class, () -> read(content)).getMessage();
    }

    private static byte[] bytes(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }
}

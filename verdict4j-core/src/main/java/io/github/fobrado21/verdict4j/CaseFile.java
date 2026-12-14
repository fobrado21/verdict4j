package io.github.fobrado21.verdict4j;

import io.github.fobrado21.verdict4j.JsonValue.JsonBoolean;
import io.github.fobrado21.verdict4j.JsonValue.JsonNumber;
import io.github.fobrado21.verdict4j.JsonValue.JsonObject;
import io.github.fobrado21.verdict4j.JsonValue.JsonString;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Reads cases from a JSON Lines file: UTF-8, one JSON object per line.
 *
 * <pre>
 * {"id": "order-1", "input": "Where is order 1234?", "expected": {"orderNumber": "1234"}}
 * {"id": "order-2", "input": "Cancel order 5678", "expected": {"orderNumber": "5678"}}
 * </pre>
 *
 * <p>{@code id} and {@code input} are required strings, and ids must be unique. {@code expected}
 * is optional; its values can be strings, numbers or booleans, and are kept exactly as written.
 * Blank lines are skipped. Anything else is refused with the line number: unknown keys, a key given
 * twice, or more than one object on a line. Being strict means a typo can't quietly turn a check
 * off.
 */
public final class CaseFile {

    private CaseFile() {}

    /**
     * Reads every case from {@code in}. Doesn't close the stream.
     *
     * @param source a name for error messages, usually the file name
     * @throws IllegalArgumentException if the content isn't a valid case file
     * @throws UncheckedIOException if reading fails
     */
    public static List<Case> read(InputStream in, String source) {
        Objects.requireNonNull(in, "in");
        Objects.requireNonNull(source, "source");
        byte[] bytes;
        try {
            bytes = in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("couldn't read " + source, e);
        }

        List<Case> cases = new ArrayList<>();
        Map<String, Integer> lineOfId = new HashMap<>();
        // Lines are split as bytes and decoded one by one, so a bad byte is reported on its own line.
        int lineStart = startsWithBom(bytes) ? 3 : 0;
        int lineNumber = 0;
        while (lineStart < bytes.length) {
            int newline = indexOfNewline(bytes, lineStart);
            int lineEnd = newline < 0 ? bytes.length : newline;
            lineNumber++;
            String line = decode(bytes, lineStart, lineEnd, source, lineNumber);
            if (!line.isBlank()) {
                Case parsed = parse(line, source, lineNumber);
                Integer firstLine = lineOfId.putIfAbsent(parsed.id(), lineNumber);
                if (firstLine != null) {
                    throw error(source, lineNumber,
                            "duplicate id \"" + parsed.id() + "\", first used on line " + firstLine);
                }
                cases.add(parsed);
            }
            lineStart = lineEnd + 1;
        }
        if (cases.isEmpty()) {
            throw new IllegalArgumentException(source + " has no cases");
        }
        return List.copyOf(cases);
    }

    private static Case parse(String line, String source, int lineNumber) {
        JsonValue value;
        try {
            value = Json.parse(line);
        } catch (JsonException e) {
            if (e.atEnd() && line.stripLeading().startsWith("{")) {
                throw error(source, lineNumber,
                        "the line ends before the JSON object does; each case must fit on one line");
            }
            throw new IllegalArgumentException(
                    source + " line " + lineNumber + ", column " + e.column() + ": " + e.getMessage(), e);
        }
        if (!(value instanceof JsonObject object)) {
            throw error(source, lineNumber, "each line must be one JSON object");
        }

        String id = null;
        String input = null;
        Map<String, String> expected = Map.of();
        for (Map.Entry<String, JsonValue> member : object.members().entrySet()) {
            switch (member.getKey()) {
                case "id" -> id = string(member.getValue(), "id", source, lineNumber);
                case "input" -> input = string(member.getValue(), "input", source, lineNumber);
                case "expected" -> expected = expected(member.getValue(), source, lineNumber);
                default -> throw error(source, lineNumber,
                        "unknown key \"" + member.getKey() + "\"; a case has id, input and expected");
            }
        }
        if (id == null) {
            throw error(source, lineNumber, "missing \"id\"");
        }
        if (id.isEmpty()) {
            throw error(source, lineNumber, "\"id\" can't be empty");
        }
        if (input == null) {
            throw error(source, lineNumber, "missing \"input\"");
        }
        return Case.of(id, input, expected);
    }

    private static String string(JsonValue value, String key, String source, int lineNumber) {
        if (!(value instanceof JsonString string)) {
            throw error(source, lineNumber, "\"" + key + "\" must be a string");
        }
        return string.value();
    }

    private static Map<String, String> expected(JsonValue value, String source, int lineNumber) {
        if (!(value instanceof JsonObject object)) {
            throw error(source, lineNumber, "\"expected\" must be an object");
        }
        Map<String, String> expected = new LinkedHashMap<>();
        object.members().forEach((name, member) -> {
            if (member instanceof JsonString string) {
                expected.put(name, string.value());
            } else if (member instanceof JsonNumber number) {
                expected.put(name, number.text());
            } else if (member instanceof JsonBoolean bool) {
                expected.put(name, String.valueOf(bool.value()));
            } else {
                throw error(source, lineNumber, "expected \"" + name + "\" must be a string, number or boolean");
            }
        });
        return expected;
    }

    private static String decode(byte[] bytes, int start, int end, String source, int lineNumber) {
        if (end > start && bytes[end - 1] == '\r') {
            end--;
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, start, end - start)).toString();
        } catch (CharacterCodingException e) {
            throw error(source, lineNumber, "not valid UTF-8");
        }
    }

    private static boolean startsWithBom(byte[] bytes) {
        return bytes.length >= 3 && bytes[0] == (byte) 0xEF && bytes[1] == (byte) 0xBB && bytes[2] == (byte) 0xBF;
    }

    private static int indexOfNewline(byte[] bytes, int from) {
        for (int i = from; i < bytes.length; i++) {
            if (bytes[i] == '\n') {
                return i;
            }
        }
        return -1;
    }

    private static IllegalArgumentException error(String source, int lineNumber, String problem) {
        return new IllegalArgumentException(source + " line " + lineNumber + ": " + problem);
    }
}

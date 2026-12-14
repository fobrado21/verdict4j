package io.github.fobrado21.verdict4j;

import java.util.List;
import java.util.Map;

/** A parsed JSON value. See {@link Json}. */
sealed interface JsonValue {

    /** Members in the order they were written. Keys are unique. */
    record JsonObject(Map<String, JsonValue> members) implements JsonValue {}

    record JsonArray(List<JsonValue> elements) implements JsonValue {}

    record JsonString(String value) implements JsonValue {}

    /** The number exactly as written, so nothing is lost to rounding. Its grammar has been checked. */
    record JsonNumber(String text) implements JsonValue {}

    record JsonBoolean(boolean value) implements JsonValue {
        static final JsonBoolean TRUE = new JsonBoolean(true);
        static final JsonBoolean FALSE = new JsonBoolean(false);
    }

    enum JsonNull implements JsonValue {
        NULL
    }

    /**
     * Every value of a key that appeared more than once, in order. Only {@link
     * Json#parseAllowingRepeatedKeys} makes these, so callers can tell the value is ambiguous.
     */
    record JsonRepeated(List<JsonValue> values) implements JsonValue {}
}

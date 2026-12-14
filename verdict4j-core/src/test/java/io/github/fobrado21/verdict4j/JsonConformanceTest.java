package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Runs every parsing test from JSONTestSuite (see src/test/resources/jsontestsuite). Files are
 * decoded as strict UTF-8 first, the way {@link CaseFile} does it, so bad bytes count as rejected.
 */
class JsonConformanceTest {

    // RFC 8259 says keys SHOULD be unique. We refuse repeats, because "field equals" can't tell which
    // one was meant.
    private static final Set<String> REJECTED_ON_PURPOSE =
            Set.of("y_object_duplicated_key.json", "y_object_duplicated_key_and_value.json");

    // The i_ files are up to the parser. Our choices, matching strict Jackson except where noted.
    private static final Map<String, Boolean> IMPLEMENTATION_DEFINED = Map.ofEntries(
            // Numbers are kept as text, so size doesn't matter.
            Map.entry("i_number_double_huge_neg_exp.json", true),
            Map.entry("i_number_huge_exp.json", true),
            Map.entry("i_number_neg_int_huge_exp.json", true),
            Map.entry("i_number_pos_double_huge_exp.json", true),
            Map.entry("i_number_real_neg_overflow.json", true),
            Map.entry("i_number_real_pos_overflow.json", true),
            Map.entry("i_number_real_underflow.json", true),
            Map.entry("i_number_too_big_neg_int.json", true),
            Map.entry("i_number_too_big_pos_int.json", true),
            Map.entry("i_number_very_big_negative_int.json", true),
            // Escaped lone surrogates are valid grammar and a Java string can hold them. Jackson
            // rejects the one in a key; we treat keys and values the same.
            Map.entry("i_object_key_lone_2nd_surrogate.json", true),
            Map.entry("i_string_1st_surrogate_but_2nd_missing.json", true),
            Map.entry("i_string_1st_valid_surrogate_2nd_invalid.json", true),
            Map.entry("i_string_incomplete_surrogates_escape_valid.json", true),
            Map.entry("i_string_incomplete_surrogate_and_escape_valid.json", true),
            Map.entry("i_string_incomplete_surrogate_pair.json", true),
            Map.entry("i_string_invalid_lonely_surrogate.json", true),
            Map.entry("i_string_invalid_surrogate.json", true),
            Map.entry("i_string_inverted_surrogates_U+1D11E.json", true),
            Map.entry("i_string_lone_second_surrogate.json", true),
            // Not valid UTF-8, so refused before parsing.
            Map.entry("i_string_invalid_utf-8.json", false),
            Map.entry("i_string_iso_latin_1.json", false),
            Map.entry("i_string_lone_utf8_continuation_byte.json", false),
            Map.entry("i_string_not_in_unicode_range.json", false),
            Map.entry("i_string_overlong_sequence_2_bytes.json", false),
            Map.entry("i_string_overlong_sequence_6_bytes.json", false),
            Map.entry("i_string_overlong_sequence_6_bytes_null.json", false),
            Map.entry("i_string_truncated-utf-8.json", false),
            Map.entry("i_string_UTF-16LE_with_BOM.json", false),
            Map.entry("i_string_UTF-8_invalid_sequence.json", false),
            Map.entry("i_string_utf16BE_no_BOM.json", false),
            Map.entry("i_string_utf16LE_no_BOM.json", false),
            Map.entry("i_string_UTF8_surrogate_U+D800.json", false),
            // Within the depth limit.
            Map.entry("i_structure_500_nested_arrays.json", true),
            // A byte order mark isn't JSON whitespace. CaseFile strips one at the start of a file.
            Map.entry("i_structure_UTF-8_BOM_empty_object.json", false));

    @ParameterizedTest(name = "{0}")
    @MethodSource("files")
    void followsTheSuite(String name) throws IOException {
        boolean accepted = accepts(read(name));

        if (name.startsWith("y_")) {
            assertEquals(!REJECTED_ON_PURPOSE.contains(name), accepted);
        } else if (name.startsWith("n_")) {
            assertEquals(false, accepted);
        } else {
            Boolean expected = IMPLEMENTATION_DEFINED.get(name);
            assertTrue(expected != null, "no decision recorded for " + name);
            assertEquals(expected, accepted);
        }
    }

    // The checks use the lenient mode, so it gets the whole suite too. Only repeated keys may differ.
    @ParameterizedTest(name = "{0}")
    @MethodSource("files")
    void followsTheSuiteWhenRepeatedKeysAreAllowed(String name) throws IOException {
        boolean accepted = accepts(read(name), Json::parseAllowingRepeatedKeys);

        if (name.startsWith("y_")) {
            assertEquals(true, accepted);
        } else if (name.startsWith("n_")) {
            assertEquals(false, accepted);
        } else {
            assertEquals(IMPLEMENTATION_DEFINED.get(name), accepted);
        }
    }

    @Test
    void theSuiteIsAllThere() throws IOException {
        assertEquals(318, files().count());
        assertEquals(IMPLEMENTATION_DEFINED.size(), files().filter(name -> name.startsWith("i_")).count());
    }

    private static boolean accepts(byte[] bytes) {
        return accepts(bytes, Json::parse);
    }

    // Anything other than our own exception (StackOverflowError included) fails the test.
    private static boolean accepts(byte[] bytes, Function<String, JsonValue> parser) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return false;
        }
        try {
            parser.apply(text);
            return true;
        } catch (JsonException e) {
            return false;
        } catch (Throwable unexpected) {
            fail("threw " + unexpected, unexpected);
            return false;
        }
    }

    static Stream<String> files() throws IOException {
        try (Stream<Path> paths = Files.list(directory())) {
            return paths.map(path -> path.getFileName().toString()).sorted().toList().stream();
        }
    }

    private static byte[] read(String name) throws IOException {
        return Files.readAllBytes(directory().resolve(name));
    }

    private static Path directory() {
        try {
            return Path.of(JsonConformanceTest.class.getResource("/jsontestsuite/test_parsing").toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}

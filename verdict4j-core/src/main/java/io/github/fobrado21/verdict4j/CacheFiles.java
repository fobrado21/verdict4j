package io.github.fobrado21.verdict4j;

import io.github.fobrado21.verdict4j.JsonValue.JsonNumber;
import io.github.fobrado21.verdict4j.JsonValue.JsonObject;
import io.github.fobrado21.verdict4j.JsonValue.JsonString;
import io.github.fobrado21.verdict4j.ResponseCache.Key;
import io.github.fobrado21.verdict4j.ResponseCache.Recorded;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;

/**
 * The answers of a {@link ResponseCache#onDisk disk cache}: one JSON file per answer, named by its
 * side and the SHA-256 of its key, holding the whole key and the answer.
 *
 * <p>The key in the file is compared with the one asked for, so a file that doesn't match, can't be
 * read, or is in another format is a miss, and the new answer replaces it. A file is written to a
 * temporary name in the same directory and then moved into place, so another JVM sharing the
 * directory sees either the whole file or none.
 */
final class CacheFiles {

    /** Part of every key: a new format reads every older file as a miss. */
    static final int FORMAT = 1;

    private static final int MOVE_ATTEMPTS = 6;

    private static final String GITIGNORE = """
            # Written by verdict4j with this directory, which holds prompts and model answers in plain
            # text. Delete this file to commit them.
            *
            """;

    private final Path directory;

    /** Creates {@code directory} if it isn't there, with a {@code .gitignore}. */
    CacheFiles(Path directory) {
        this.directory = directory;
        try {
            boolean created = !Files.isDirectory(directory);
            Files.createDirectories(directory);
            if (created) {
                writeAtomically(directory.resolve(".gitignore"), GITIGNORE);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("couldn't create the cache directory " + directory, e);
        }
    }

    /** The answer kept for {@code key}, or empty if there's none this format can read. */
    Optional<Recorded> read(Key key) {
        String text;
        try {
            text = Files.readString(file(key));
        } catch (IOException e) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(parse(text, key));
        } catch (RuntimeException e) {
            // Not JSON, a bad number or date: a file torn by hand or by a merge is simply a miss.
            return Optional.empty();
        }
    }

    void write(Key key, Recorded recorded) throws IOException {
        writeAtomically(file(key), entry(key, recorded));
    }

    Path file(Key key) {
        return directory.resolve(key.side() + "-" + sha256(keyJson(key)) + ".json");
    }

    // Every part of the key, quoted, in a fixed order: no two keys give the same text.
    static String keyJson(Key key) {
        return "{\"format\":" + FORMAT
                + ",\"model\":" + Json.quote((String) key.model())
                + ",\"side\":" + Json.quote(key.side())
                + ",\"case\":" + Json.quote(key.caseKey())
                + ",\"run\":" + key.run()
                + ",\"occurrence\":" + key.occurrence()
                + ",\"system\":" + Json.quote(key.systemPrompt())
                + ",\"user\":" + Json.quote(key.userMessage()) + "}";
    }

    // One field per line, so a change to a committed file reads well in a diff.
    static String entry(Key key, Recorded recorded) {
        ModelResponse response = recorded.response();
        StringBuilder json = new StringBuilder("{\n")
                .append("  \"format\": ").append(FORMAT).append(",\n")
                .append("  \"model\": ").append(Json.quote((String) key.model())).append(",\n")
                .append("  \"side\": ").append(Json.quote(key.side())).append(",\n")
                .append("  \"case\": ").append(Json.quote(key.caseKey())).append(",\n")
                .append("  \"run\": ").append(key.run()).append(",\n")
                .append("  \"occurrence\": ").append(key.occurrence()).append(",\n")
                .append("  \"system\": ").append(Json.quote(key.systemPrompt())).append(",\n")
                .append("  \"user\": ").append(Json.quote(key.userMessage())).append(",\n")
                .append("  \"recordedAt\": ").append(Json.quote(Instant.ofEpochMilli(recorded.recordedAtMillis())
                        .truncatedTo(ChronoUnit.SECONDS).toString())).append(",\n")
                .append("  \"session\": ").append(Json.quote(recorded.session())).append(",\n")
                .append("  \"latencyNanos\": ").append(recorded.nanos()).append(",\n")
                .append("  \"text\": ").append(Json.quote(response.text()));
        if (response.inputTokens().isPresent() && response.outputTokens().isPresent()) {
            json.append(",\n  \"inputTokens\": ").append(response.inputTokens().getAsLong())
                    .append(",\n  \"outputTokens\": ").append(response.outputTokens().getAsLong());
        }
        // A provider's own cost; a price given with withPrice is applied after the cache, never kept.
        if (response.costUsd().isPresent()) {
            json.append(",\n  \"costUsd\": ").append(Double.toString(response.costUsd().getAsDouble()));
        }
        return json.append("\n}\n").toString();
    }

    /** The answer in {@code text} if its key is {@code key} and every field reads, else null. */
    static Recorded parse(String text, Key key) {
        if (!(Json.parse(text) instanceof JsonObject object)) {
            return null;
        }
        Map<String, JsonValue> fields = object.members();
        boolean sameKey = String.valueOf(FORMAT).equals(number(fields, "format"))
                && key.model().equals(string(fields, "model"))
                && key.side().equals(string(fields, "side"))
                && key.caseKey().equals(string(fields, "case"))
                && String.valueOf(key.run()).equals(number(fields, "run"))
                && String.valueOf(key.occurrence()).equals(number(fields, "occurrence"))
                && key.systemPrompt().equals(string(fields, "system"))
                && key.userMessage().equals(string(fields, "user"));
        String answer = string(fields, "text");
        String session = string(fields, "session");
        String recordedAt = string(fields, "recordedAt");
        String nanos = number(fields, "latencyNanos");
        if (!sameKey || answer == null || session == null || recordedAt == null || nanos == null) {
            return null;
        }
        long latency = Long.parseLong(nanos);
        if (latency < 0) {
            return null;
        }
        String in = number(fields, "inputTokens");
        String out = number(fields, "outputTokens");
        String cost = number(fields, "costUsd");
        // Present but not a number, or one count without the other, is a file this format didn't write.
        if (in == null && fields.containsKey("inputTokens") || out == null && fields.containsKey("outputTokens")
                || cost == null && fields.containsKey("costUsd") || (in == null) != (out == null)) {
            return null;
        }
        // Unknown counts and cost stay unknown, never 0.
        ModelResponse response = in == null ? ModelResponse.of(answer)
                : ModelResponse.of(answer, Long.parseLong(in), Long.parseLong(out));
        if (cost != null) {
            response = response.withCostUsd(Double.parseDouble(cost));
        }
        return new Recorded(response, latency, Instant.parse(recordedAt).toEpochMilli(), session);
    }

    private static String string(Map<String, JsonValue> fields, String name) {
        return fields.get(name) instanceof JsonString s ? s.value() : null;
    }

    private static String number(Map<String, JsonValue> fields, String name) {
        return fields.get(name) instanceof JsonNumber n ? n.text() : null;
    }

    // A whole file or none: a reader in another JVM never sees half of one.
    private void writeAtomically(Path target, String text) throws IOException {
        Path temp = Files.createTempFile(directory, target.getFileName() + ".", ".tmp");
        try {
            Files.writeString(temp, text, StandardCharsets.UTF_8);
            for (int attempt = 1; ; attempt++) {
                try {
                    try {
                        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException e) {
                        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                    break;
                } catch (AccessDeniedException e) {
                    // Windows won't replace a file that another process is moving into place or has
                    // open without sharing at that moment. Seen with two writers on one directory.
                    if (attempt == MOVE_ATTEMPTS) {
                        throw e;
                    }
                    try {
                        Thread.sleep(attempt * 5L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw e;
                    }
                }
            }
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException e) {
                // A stray temporary file is harmless: no key reads it.
            }
        }
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK has SHA-256", e);
        }
    }

    @Override
    public String toString() {
        return directory.toString();
    }
}

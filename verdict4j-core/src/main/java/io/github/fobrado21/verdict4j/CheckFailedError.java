package io.github.fobrado21.verdict4j;

/** A check on an answer failed. An AssertionError, so test frameworks report it as one. */
final class CheckFailedError extends AssertionError {

    private static final long serialVersionUID = 1L;

    CheckFailedError(String message) {
        super(message);
    }
}

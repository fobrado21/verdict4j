package io.github.fobrado21.verdict4j;

/** Text that isn't valid JSON. The message says what's wrong; {@link #column()} says where. */
final class JsonException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int column;
    private final boolean atEnd;

    JsonException(String problem, int column, boolean atEnd) {
        super(problem);
        this.column = column;
        this.atEnd = atEnd;
    }

    /** 1-based, counting characters as a person sees them (an emoji is one). */
    int column() {
        return column;
    }

    /** True when the text ran out before the value was complete. */
    boolean atEnd() {
        return atEnd;
    }
}

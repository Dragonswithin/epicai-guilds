package ai.epic.guilds.storage;

import java.util.Objects;

/**
 * Read-only lookup of a durable caller-owned operation before the caller
 * reconstructs mutable preconditions or randomly selected results.
 */
public record CallerOperationLookup<T>(Outcome outcome, T result) {
    public CallerOperationLookup {
        Objects.requireNonNull(outcome, "outcome");
        if (outcome == Outcome.REPLAYED && result == null) {
            throw new IllegalArgumentException("replayed caller operation requires a result");
        }
        if (outcome != Outcome.REPLAYED && result != null) {
            throw new IllegalArgumentException("only replayed caller operations may include a result");
        }
    }

    public static <T> CallerOperationLookup<T> notFound() {
        return new CallerOperationLookup<>(Outcome.NOT_FOUND, null);
    }

    public static <T> CallerOperationLookup<T> replayed(T result) {
        return new CallerOperationLookup<>(Outcome.REPLAYED, Objects.requireNonNull(result, "result"));
    }

    public static <T> CallerOperationLookup<T> conflict() {
        return new CallerOperationLookup<>(Outcome.OPERATION_ID_CONFLICT, null);
    }

    public enum Outcome {
        NOT_FOUND,
        REPLAYED,
        OPERATION_ID_CONFLICT
    }
}

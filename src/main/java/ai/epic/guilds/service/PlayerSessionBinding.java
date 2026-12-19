package ai.epic.guilds.service;

import java.util.Objects;
import java.util.function.Predicate;

final class PlayerSessionBinding {
    private PlayerSessionBinding() {
    }

    static <T> boolean isCurrent(
            T expectedSession,
            T currentSession,
            Predicate<? super T> isConnected
    ) {
        Objects.requireNonNull(isConnected, "isConnected");
        return expectedSession != null
                && expectedSession == currentSession
                && isConnected.test(expectedSession);
    }

    static <T> boolean hasConnectedReplacement(
            T expectedSession,
            T currentSession,
            Predicate<? super T> isConnected
    ) {
        Objects.requireNonNull(isConnected, "isConnected");
        return currentSession != null
                && currentSession != expectedSession
                && isConnected.test(currentSession);
    }

    static <T> boolean mayAccessPlayerData(
            boolean currentSessionRequired,
            T requestedSession,
            T currentSession,
            Predicate<? super T> isConnected
    ) {
        return currentSessionRequired
                ? isCurrent(requestedSession, currentSession, isConnected)
                : !hasConnectedReplacement(requestedSession, currentSession, isConnected);
    }

    static <T> boolean quitOwnsCleanup(
            T quittingSession,
            T currentSession,
            Predicate<? super T> isConnected
    ) {
        return !hasConnectedReplacement(quittingSession, currentSession, isConnected);
    }
}

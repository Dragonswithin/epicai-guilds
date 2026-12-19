package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PlayerSessionBindingTest {
    @Test
    void onlyTheExactConnectedSessionMayReceiveHydrationSuccess() {
        Session requested = new Session(true);
        Session replacement = new Session(true);
        Session disconnected = new Session(false);

        assertThat(PlayerSessionBinding.isCurrent(
                requested, requested, Session::connected)).isTrue();
        assertThat(PlayerSessionBinding.isCurrent(
                requested, replacement, Session::connected)).isFalse();
        assertThat(PlayerSessionBinding.isCurrent(
                disconnected, disconnected, Session::connected)).isFalse();
    }

    @Test
    void lateOldSessionQuitCannotOwnCleanupAfterReplacementConnects() {
        Session oldSession = new Session(false);
        Session replacement = new Session(true);

        assertThat(PlayerSessionBinding.quitOwnsCleanup(
                oldSession, replacement, Session::connected)).isFalse();
        assertThat(PlayerSessionBinding.quitOwnsCleanup(
                replacement, replacement, Session::connected)).isTrue();
        assertThat(PlayerSessionBinding.quitOwnsCleanup(
                oldSession, new Session(false), Session::connected)).isTrue();
    }

    @Test
    void staleSessionCannotInspectPlayerDataMarkersForReplacement() {
        Session oldSession = new Session(false);
        Session replacement = new Session(true);

        assertThat(PlayerSessionBinding.mayAccessPlayerData(
                true, oldSession, replacement, Session::connected)).isFalse();
        assertThat(PlayerSessionBinding.mayAccessPlayerData(
                true, replacement, replacement, Session::connected)).isTrue();
        assertThat(PlayerSessionBinding.mayAccessPlayerData(
                false, oldSession, null, Session::connected)).isTrue();
        assertThat(PlayerSessionBinding.mayAccessPlayerData(
                false, oldSession, replacement, Session::connected)).isFalse();
    }

    private record Session(boolean connected) {
    }
}

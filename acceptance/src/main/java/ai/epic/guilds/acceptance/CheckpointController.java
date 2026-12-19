package ai.epic.guilds.acceptance;

import ai.epic.guilds.spi.MutationBoundary;
import ai.epic.guilds.spi.MutationBoundaryHold;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * The one-shot fault control behind the restart matrix: holds at most one {@link CheckpointArm}
 * and suspends the first matching mutation at its {@link MutationBoundary}. Replaces the HELGuilds
 * data-folder marker: the arm lives only in this plugin's memory, so a restart disarms it and the
 * shipped jar holds no way to arm anything.
 *
 * <p>State: {@code armed} until matched, disarmed or expired, then {@code trip} once matched. A
 * trip leaves a player mutation gate held in EpicAI Guilds, which only a restart clears, so
 * {@link #arm} refuses after one: each boot proves at most one case.
 *
 * <p>Threading: EpicAI Guilds calls {@link #holdAt} on the server thread or a storage completion,
 * and commands arrive on the server thread, so every member is synchronized. {@code onTrip} runs
 * inside that lock and must only schedule work.
 */
final class CheckpointController implements MutationBoundaryHold {
    /** One matched arm. */
    record Trip(MutationBoundary checkpoint, UUID player, UUID operationId, String kind, Instant at) {
    }

    private final Clock clock;
    private final Logger logger;
    private final Consumer<Trip> onTrip;
    private CheckpointArm armed;
    private Trip trip;

    CheckpointController(Clock clock, Logger logger, Consumer<Trip> onTrip) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.onTrip = Objects.requireNonNull(onTrip, "onTrip");
    }

    /** Arms one checkpoint; refuses a second arm and any arm after a trip. */
    synchronized void arm(CheckpointArm arm) {
        Objects.requireNonNull(arm, "arm");
        if (trip != null) {
            throw new IllegalStateException(
                    "a checkpoint already tripped this boot; restart before arming another");
        }
        if (armed() != null) {
            throw new IllegalStateException("a checkpoint is already armed; disarm it first");
        }
        armed = arm;
        logger.warning("GUILDS_ACCEPT armed checkpoint=" + arm.checkpoint()
                + " player=" + arm.player()
                + (arm.kind() == null ? "" : " kind=" + arm.kind())
                + " expiresAt=" + arm.expiresAt());
    }

    /** Clears any arm. Returns whether one was active. */
    synchronized boolean disarm() {
        boolean wasArmed = armed() != null;
        armed = null;
        return wasArmed;
    }

    /** The live arm, or null; an expired arm is dropped here. */
    synchronized CheckpointArm armed() {
        if (armed != null && !armed.expiresAt().isAfter(clock.instant())) {
            logger.warning("GUILDS_ACCEPT arm expired without a trip: " + armed.checkpoint());
            armed = null;
        }
        return armed;
    }

    synchronized Trip trip() {
        return trip;
    }

    @Override
    public synchronized boolean holdAt(
            MutationBoundary boundary,
            UUID playerUuid,
            UUID operationId,
            String benefitKind
    ) {
        CheckpointArm arm = armed();
        if (arm == null
                || arm.checkpoint() != boundary
                || !arm.player().equals(playerUuid)
                || !Objects.equals(arm.kind(), benefitKind)) {
            return false;
        }
        armed = null;
        trip = new Trip(boundary, playerUuid, operationId, benefitKind, clock.instant());
        logger.severe("GUILDS_ACCEPT checkpoint tripped: checkpoint=" + boundary
                + " player=" + playerUuid
                + " operationId=" + operationId
                + (benefitKind == null ? "" : " kind=" + benefitKind)
                + ". The operation is suspended with its player mutation gate held."
                + " Disconnect the player, then restart the test server.");
        onTrip.accept(trip);
        return true;
    }
}

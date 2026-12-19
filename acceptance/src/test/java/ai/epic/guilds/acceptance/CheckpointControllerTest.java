package ai.epic.guilds.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.acceptance.CheckpointController.Trip;
import ai.epic.guilds.spi.MutationBoundary;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/** The one-shot arm rules, carried over from the file marker they replaced. */
class CheckpointControllerTest {
    private static final Instant NOW = Instant.parse("2026-11-02T08:00:00Z");
    private static final UUID PLAYER = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID OPERATION = UUID.fromString("20000000-0000-0000-0000-000000000002");
    private static final Logger LOGGER = Logger.getLogger(CheckpointControllerTest.class.getName());

    static {
        LOGGER.setUseParentHandlers(false);
    }

    private static final class MovableClock extends Clock {
        private Instant now = NOW;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final MovableClock clock = new MovableClock();
    private final List<Trip> trips = new ArrayList<>();
    private final CheckpointController controller =
            new CheckpointController(clock, LOGGER, trips::add);

    @Test
    void matchingArmTripsExactlyOnceAndIsSpent() {
        arm("PAID_MEMBERSHIP_PREPARED", null);

        assertThat(hold(MutationBoundary.PAID_MEMBERSHIP_PREPARED, PLAYER, null)).isTrue();
        assertThat(controller.armed()).isNull();
        assertThat(hold(MutationBoundary.PAID_MEMBERSHIP_PREPARED, PLAYER, null)).isFalse();

        assertThat(trips).hasSize(1);
        Trip trip = controller.trip();
        assertThat(trip.checkpoint()).isEqualTo(MutationBoundary.PAID_MEMBERSHIP_PREPARED);
        assertThat(trip.player()).isEqualTo(PLAYER);
        assertThat(trip.operationId()).isEqualTo(OPERATION);
        assertThat(trip.at()).isEqualTo(NOW);
    }

    @Test
    void playerOrCheckpointMismatchLeavesTheArmInPlace() {
        arm("ASSIGNMENT_TURN_IN_DEBITED", null);

        assertThat(hold(MutationBoundary.ASSIGNMENT_TURN_IN_PREPARED, PLAYER, null)).isFalse();
        assertThat(hold(MutationBoundary.ASSIGNMENT_TURN_IN_DEBITED, UUID.randomUUID(), null)).isFalse();
        assertThat(controller.armed()).isNotNull();
    }

    @Test
    void benefitArmRequiresTheExactKind() {
        arm("ATOMIC_BENEFIT_APPLIED", "BOOST_USE");

        assertThat(hold(MutationBoundary.ATOMIC_BENEFIT_APPLIED, PLAYER, "KIT_CLAIM")).isFalse();
        assertThat(controller.armed()).isNotNull();
        assertThat(hold(MutationBoundary.ATOMIC_BENEFIT_APPLIED, PLAYER, "BOOST_USE")).isTrue();
    }

    @Test
    void expiredArmNeverTrips() {
        arm("PAID_MEMBERSHIP_DEBITED", null);
        clock.now = NOW.plusSeconds(61);

        assertThat(hold(MutationBoundary.PAID_MEMBERSHIP_DEBITED, PLAYER, null)).isFalse();
        assertThat(controller.armed()).isNull();
        assertThat(controller.trip()).isNull();
    }

    @Test
    void armRefusesASecondArmAndAnyArmAfterATrip() {
        arm("KIT_PACKAGE_UNPACK_PREPARED", null);
        assertThatThrownBy(() -> arm("KIT_PACKAGE_UNPACK_APPLIED", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already armed");

        assertThat(hold(MutationBoundary.KIT_PACKAGE_UNPACK_PREPARED, PLAYER, null)).isTrue();
        assertThatThrownBy(() -> arm("KIT_PACKAGE_UNPACK_APPLIED", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already tripped");
    }

    @Test
    void disarmClearsAnArmAndReportsWhetherThereWasOne() {
        arm("PAID_MEMBERSHIP_PREPARED", null);

        assertThat(controller.disarm()).isTrue();
        assertThat(controller.disarm()).isFalse();
        assertThat(hold(MutationBoundary.PAID_MEMBERSHIP_PREPARED, PLAYER, null)).isFalse();
    }

    @Test
    void parseRefusesEveryMalformedRequest() {
        assertThatThrownBy(() -> parse("NOT_A_CHECKPOINT", PLAYER.toString(), null, 60))
                .hasMessageContaining("unknown checkpoint");
        assertThatThrownBy(() -> parse("PAID_MEMBERSHIP_PREPARED", "not-a-uuid", null, 60))
                .hasMessageContaining("canonical UUID");
        assertThatThrownBy(() -> parse("ATOMIC_BENEFIT_PREPARED", PLAYER.toString(), null, 60))
                .hasMessageContaining("requires a kind");
        assertThatThrownBy(() -> parse("ATOMIC_BENEFIT_PREPARED", PLAYER.toString(), "NOT_A_KIND", 60))
                .hasMessageContaining("requires a kind");
        assertThatThrownBy(() -> parse("PAID_MEMBERSHIP_PREPARED", PLAYER.toString(), "KIT_CLAIM", 60))
                .hasMessageContaining("only at an Atomic-benefit");
        assertThatThrownBy(() -> parse("PAID_MEMBERSHIP_PREPARED", PLAYER.toString(), null, 29))
                .hasMessageContaining("ttl");
        assertThatThrownBy(() -> parse("PAID_MEMBERSHIP_PREPARED", PLAYER.toString(), null, 601))
                .hasMessageContaining("ttl");
    }

    private void arm(String checkpoint, String kind) {
        controller.arm(parse(checkpoint, PLAYER.toString(), kind, 60));
    }

    private static CheckpointArm parse(String checkpoint, String player, String kind, long ttl) {
        return CheckpointArm.parse(checkpoint, player, kind, ttl, NOW);
    }

    private boolean hold(MutationBoundary boundary, UUID player, String kind) {
        return controller.holdAt(boundary, player, OPERATION, kind);
    }
}

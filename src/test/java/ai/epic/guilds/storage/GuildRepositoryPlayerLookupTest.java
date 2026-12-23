package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.domain.PlayerRecovery;
import java.io.File;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Covers the reads of {@link GuildRepository} that find a stored player by name and name the open
 * receipt that reserves one.
 */
class GuildRepositoryPlayerLookupTest {
    private static final Instant NOW = Instant.parse("2026-07-14T19:00:00Z");

    @TempDir
    File folder;

    private final GuildRepository repository = new GuildRepository();

    @BeforeEach
    void open() {
        repository.open(folder);
    }

    @AfterEach
    void close() {
        repository.close();
    }

    @Test
    void findsEveryPlayerWhoLastJoinedWithThatNameInAnyCase() {
        UUID first = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID second = UUID.fromString("00000000-0000-0000-0000-000000000002");
        repository.joinGuild(second, "SAM", "farmer", NOW);
        repository.joinGuild(first, "Sam", "miner", NOW);
        repository.joinGuild(UUID.randomUUID(), "Samantha", "miner", NOW);

        assertThat(repository.findPlayersNamed("sam")).extracting(PlayerGuildState::playerUuid).containsExactly(first, second);
        assertThat(repository.findPlayersNamed("S%")).isEmpty();
        assertThat(repository.findPlayersNamed("Nobody")).isEmpty();
    }

    @Test
    void namesTheOpenReceiptForWhichChangesAreRefused() {
        UUID player = UUID.randomUUID();
        repository.joinGuild(player, "Sam", "miner", NOW);
        assertThat(repository.reservingRecovery(player)).isEmpty();
        assertThat(clearAssignments(player)).isEqualTo(PlayerStateMutationResult.Outcome.APPLIED);

        UUID operation = UUID.randomUUID();
        repository.prepareKitClaimReceipt(operation, player, "miner", "starter", 1, 3_600L, new byte[] {1}, NOW);

        assertThat(repository.reservingRecovery(player)).contains(PlayerRecovery.KIT_BOOST_OR_SHOP);
        assertThat(clearAssignments(player)).as("storage refuses for the same receipt")
                .isEqualTo(PlayerStateMutationResult.Outcome.PRECONDITION_FAILED);
        assertThat(repository.reservingRecovery(UUID.randomUUID())).isEmpty();
    }

    private PlayerStateMutationResult.Outcome clearAssignments(UUID player) {
        return repository.mutatePlayerState(PlayerStateMutation.clearAssignments(
                UUID.randomUUID(), player, "Sam", "miner", 0, 1, NOW)).outcome();
    }
}

package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.storage.AtomicBenefitReceipt;
import ai.epic.guilds.storage.GuildRepository;
import java.io.File;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuildServiceAtomicTrustedReplayTest {
    private static final Instant NOW = Instant.parse("2026-07-13T20:00:00Z");
    private static final LocalDate TODAY = LocalDate.parse("2026-07-13");

    @TempDir
    File tempDir;

    private GuildRepository repository;
    private GuildService service;

    @BeforeEach
    void openRepository() {
        repository = new GuildRepository();
        repository.open(tempDir);
        service = new GuildService(
                repository,
                new MessageService(),
                Clock.fixed(NOW.plusSeconds(30), ZoneOffset.UTC)
        );
    }

    @AfterEach
    void closeRepository() {
        repository.close();
    }

    @Test
    void committedKitRetriesCompleteOncePerCallWithoutTouchingPlayerEffects() {
        UUID playerId = member();
        UUID operationId = UUID.randomUUID();
        prepareKit(operationId, playerId);
        applyAndCommit(operationId);
        AtomicInteger unexpectedPlayerCalls = new AtomicInteger();
        Player player = replayOnlyPlayer(playerId, unexpectedPlayerCalls);
        List<GuildService.TrustedResult<Void>> first = new ArrayList<>();
        List<GuildService.TrustedResult<Void>> second = new ArrayList<>();

        service.trustedClaimKit(operationId, player, "Starter", "first-retry", first::add);
        service.trustedClaimKit(operationId, player, "starter", "second-retry", second::add);

        assertThat(first).singleElement().satisfies(result -> {
            assertThat(result.success()).isTrue();
            assertThat(result.code()).isEqualTo("replayed");
        });
        assertThat(second).singleElement().satisfies(result -> {
            assertThat(result.success()).isTrue();
            assertThat(result.code()).isEqualTo("replayed");
        });
        assertThat(unexpectedPlayerCalls).hasValue(0);
    }

    @Test
    void settledBoostRetryCompletesWithoutReapplyingEffect() {
        UUID playerId = member();
        UUID operationId = UUID.randomUUID();
        repository.prepareBoostUseReceipt(
                operationId,
                playerId,
                "miner",
                "haste",
                2,
                TODAY,
                2,
                new byte[] {5, 6, 7, 8},
                NOW
        );
        applyAndCommit(operationId);
        repository.settleAtomicBenefitReceipt(operationId, NOW.plusSeconds(4));
        AtomicInteger unexpectedPlayerCalls = new AtomicInteger();
        List<GuildService.TrustedResult<Void>> results = new ArrayList<>();

        service.trustedActivateBoost(
                operationId,
                replayOnlyPlayer(playerId, unexpectedPlayerCalls),
                "HASTE",
                "retry",
                results::add
        );

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.success()).isTrue();
            assertThat(result.code()).isEqualTo("replayed");
        });
        assertThat(unexpectedPlayerCalls).hasValue(0);
    }

    @Test
    void committedReceiptWithAmbiguousPlayerDataRequiresRecovery() {
        UUID playerId = member();
        UUID operationId = UUID.randomUUID();
        prepareKit(operationId, playerId);
        applyAndCommit(operationId);
        repository.markAtomicBenefitPlayerDataAmbiguous(operationId);
        AtomicInteger unexpectedPlayerCalls = new AtomicInteger();
        List<GuildService.TrustedResult<Void>> results = new ArrayList<>();

        service.trustedClaimKit(
                operationId,
                replayOnlyPlayer(playerId, unexpectedPlayerCalls),
                "starter",
                "retry",
                results::add
        );

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("recovery_required");
        });
        assertThat(unexpectedPlayerCalls).hasValue(0);
    }

    @Test
    void lostPrepareAcknowledgementLooksUpAndResumesExactPreparedReceipt() {
        UUID playerId = member();
        UUID operationId = UUID.randomUUID();
        prepareKit(operationId, playerId);
        AtomicBenefitReceipt stored = repository.atomicBenefitReceipt(operationId);
        List<AtomicBenefitReceipt> resumed = new ArrayList<>();
        AtomicInteger unexpectedTerminals = new AtomicInteger();
        AtomicInteger unexpectedPlayerCalls = new AtomicInteger();

        service.reconcileAtomicBenefitPrepareAcknowledgement(
                replayOnlyPlayer(playerId, unexpectedPlayerCalls),
                prepareIntent(stored),
                "test lost prepare acknowledgement",
                new IllegalStateException("prepare acknowledgement lost twice"),
                resumed::add,
                ignored -> unexpectedTerminals.incrementAndGet(),
                unexpectedTerminals::incrementAndGet,
                unexpectedTerminals::incrementAndGet,
                unexpectedTerminals::incrementAndGet
        );

        assertThat(resumed).containsExactly(stored);
        assertThat(unexpectedTerminals).hasValue(0);
        assertThat(unexpectedPlayerCalls).hasValue(0);
    }

    @Test
    void trustedLookupClassifiesConflictPreparedAppliedAndCancelledReceipts() {
        assertReplayCode(AtomicBenefitReceipt.State.PREPARED, "starter", "mutation_in_progress");
        assertReplayCode(AtomicBenefitReceipt.State.APPLIED, "starter", "recovery_required");
        assertReplayCode(AtomicBenefitReceipt.State.CANCELLED, "starter", "cancelled");
        assertReplayCode(AtomicBenefitReceipt.State.COMMITTED, "different-kit", "operation_id_conflict");
    }

    private void assertReplayCode(
            AtomicBenefitReceipt.State targetState,
            String requestedKit,
            String expectedCode
    ) {
        UUID playerId = member();
        UUID operationId = UUID.randomUUID();
        prepareKit(operationId, playerId);
        if (targetState == AtomicBenefitReceipt.State.APPLIED
                || targetState == AtomicBenefitReceipt.State.COMMITTED) {
            repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
            repository.markAtomicBenefitReceiptApplied(operationId, NOW.plusSeconds(2));
        }
        if (targetState == AtomicBenefitReceipt.State.COMMITTED) {
            repository.commitAtomicBenefitReceipt(operationId, NOW.plusSeconds(3));
        } else if (targetState == AtomicBenefitReceipt.State.CANCELLED) {
            repository.cancelAtomicBenefitReceipt(operationId, NOW.plusSeconds(1));
        }
        List<GuildService.TrustedResult<Void>> results = new ArrayList<>();

        service.trustedClaimKit(
                operationId,
                replayOnlyPlayer(playerId, new AtomicInteger()),
                requestedKit,
                "retry",
                results::add
        );

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo(expectedCode);
        });
    }

    private UUID member() {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(60));
        repository.setProgress(playerId, 0, 3, NOW.minusSeconds(30));
        return playerId;
    }

    private void prepareKit(UUID operationId, UUID playerId) {
        repository.prepareKitClaimReceipt(
                operationId,
                playerId,
                "miner",
                "starter",
                2,
                3_600L,
                new byte[] {1, 2, 3, 4},
                NOW
        );
    }

    private void applyAndCommit(UUID operationId) {
        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
        repository.markAtomicBenefitReceiptApplied(operationId, NOW.plusSeconds(2));
        repository.commitAtomicBenefitReceipt(operationId, NOW.plusSeconds(3));
    }

    private AtomicBenefitOrchestration.PrepareIntent prepareIntent(
            AtomicBenefitReceipt receipt
    ) {
        return new AtomicBenefitOrchestration.PrepareIntent(
                receipt.operationId(),
                receipt.kind(),
                receipt.playerId(),
                receipt.guildId(),
                receipt.subject(),
                receipt.variant(),
                receipt.payload(),
                receipt.requiredLevel(),
                receipt.kitCooldownSeconds(),
                receipt.boostDate(),
                receipt.boostMaxUses(),
                receipt.shopQuantity(),
                receipt.shopPrice(),
                receipt.shopCurrency(),
                receipt.preparedAt()
        );
    }

    private Player replayOnlyPlayer(UUID playerId, AtomicInteger unexpectedCalls) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "ReplayOnlyPlayer[" + playerId + "]";
                    default -> {
                        unexpectedCalls.incrementAndGet();
                        throw new AssertionError(
                                "Trusted receipt replay touched Player#" + method.getName());
                    }
                }
        );
    }
}

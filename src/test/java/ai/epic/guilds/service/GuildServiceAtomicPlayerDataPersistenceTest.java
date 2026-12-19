package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.storage.AtomicBenefitReceipt;
import ai.epic.guilds.storage.AtomicBenefitReceiptCommitResult;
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
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class GuildServiceAtomicPlayerDataPersistenceTest {
    private static final Instant NOW = Instant.parse("2026-07-13T20:00:00Z");
    private static final byte[] PAYLOAD = {1, 2, 3, 4};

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

    @ParameterizedTest
    @EnumSource(AtomicBenefitReceipt.Kind.class)
    void activeSaveFailureLeavesEveryBenefitAmbiguousAndUncommitted(
            AtomicBenefitReceipt.Kind kind
    ) {
        UUID playerId = member();
        UUID operationId = prepared(kind, playerId);
        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
        AtomicBenefitReceipt applied = repository.markAtomicBenefitReceiptApplied(
                operationId, NOW.plusSeconds(2));
        List<AtomicBenefitReceipt> successes = new ArrayList<>();
        List<Throwable> failures = new ArrayList<>();

        service.persistAtomicBenefitPlayerData(
                player(playerId, true),
                applied,
                "test atomic save",
                () -> true,
                successes::add,
                failures::add
        );

        assertThat(successes).isEmpty();
        assertThat(failures).extracting(Throwable::getMessage)
                .containsExactly("injected player save failure");
        AtomicBenefitReceipt retained = repository.atomicBenefitReceipt(operationId);
        assertThat(retained.state()).isEqualTo(AtomicBenefitReceipt.State.APPLIED);
        assertThat(retained.playerDataAmbiguous()).isTrue();
        assertThat(repository.commitAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(3)).outcome())
                .isEqualTo(AtomicBenefitReceiptCommitResult.Outcome.PRECONDITION_FAILED);
    }

    @ParameterizedTest
    @EnumSource(AtomicBenefitReceipt.Kind.class)
    void recoveredSaveFailureAlsoLeavesEveryBenefitQuarantinable(
            AtomicBenefitReceipt.Kind kind
    ) {
        UUID playerId = member();
        UUID operationId = prepared(kind, playerId);
        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
        repository.markAtomicBenefitReceiptApplied(operationId, NOW.plusSeconds(2));
        repository.markAtomicBenefitReceiptRecovering(operationId, NOW.plusSeconds(3));
        AtomicBenefitReceipt resumed = repository.completeAtomicBenefitRecovery(
                operationId, NOW.plusSeconds(4));
        List<Throwable> failures = new ArrayList<>();

        service.persistAtomicBenefitPlayerData(
                player(playerId, true),
                resumed,
                "test recovered atomic save",
                () -> true,
                ignored -> { },
                failures::add
        );

        assertThat(failures).hasSize(1);
        AtomicBenefitReceipt retained = repository.atomicBenefitReceipt(operationId);
        assertThat(retained.playerDataAmbiguous()).isTrue();
        assertThat(AtomicBenefitRecoveryPolicy.decide(
                AtomicBenefitRecoveryPolicy.Context.FRESH_JOIN,
                0L,
                retained
        )).isEqualTo(AtomicBenefitRecoveryPolicy.Action.QUARANTINE);
    }

    @Test
    void replacementSessionBeforeSaveNeverTouchesStalePlayerOrClearsAmbiguity() {
        UUID playerId = member();
        UUID operationId = prepared(AtomicBenefitReceipt.Kind.KIT_CLAIM, playerId);
        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
        AtomicBenefitReceipt applied = repository.markAtomicBenefitReceiptApplied(
                operationId, NOW.plusSeconds(2));
        AtomicInteger saveCalls = new AtomicInteger();
        List<Throwable> failures = new ArrayList<>();

        service.persistAtomicBenefitPlayerData(
                player(playerId, false, saveCalls),
                applied,
                "test stale session",
                () -> false,
                ignored -> { },
                failures::add
        );

        assertThat(saveCalls).hasValue(0);
        assertThat(failures).extracting(Throwable::getMessage)
                .containsExactly("test stale session: player session changed before save");
        assertThat(repository.atomicBenefitReceipt(operationId).playerDataAmbiguous()).isTrue();
    }

    @Test
    void successfulSaveClearsAmbiguityBeforeCommitCanAdvance() {
        UUID playerId = member();
        UUID operationId = prepared(AtomicBenefitReceipt.Kind.KIT_CLAIM, playerId);
        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
        AtomicBenefitReceipt applied = repository.markAtomicBenefitReceiptApplied(
                operationId, NOW.plusSeconds(2));
        AtomicInteger saveCalls = new AtomicInteger();
        List<AtomicBenefitReceipt> successes = new ArrayList<>();
        List<Throwable> failures = new ArrayList<>();

        service.persistAtomicBenefitPlayerData(
                player(playerId, false, saveCalls),
                applied,
                "test successful atomic save",
                () -> true,
                successes::add,
                failures::add
        );

        assertThat(saveCalls).hasValue(1);
        assertThat(failures).isEmpty();
        assertThat(successes).singleElement().satisfies(confirmed -> {
            assertThat(confirmed.state()).isEqualTo(AtomicBenefitReceipt.State.APPLIED);
            assertThat(confirmed.playerDataAmbiguous()).isFalse();
        });
        assertThat(repository.commitAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(3)).outcome())
                .isEqualTo(AtomicBenefitReceiptCommitResult.Outcome.COMMITTED);
    }

    private UUID member() {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(60));
        repository.setProgress(playerId, 0, 3, NOW.minusSeconds(30));
        return playerId;
    }

    private UUID prepared(AtomicBenefitReceipt.Kind kind, UUID playerId) {
        UUID operationId = UUID.randomUUID();
        switch (kind) {
            case KIT_CLAIM -> repository.prepareKitClaimReceipt(
                    operationId, playerId, "miner", "starter", 2, 3_600L, PAYLOAD, NOW);
            case BOOST_USE -> repository.prepareBoostUseReceipt(
                    operationId,
                    playerId,
                    "miner",
                    "haste",
                    2,
                    LocalDate.parse("2026-07-13"),
                    2,
                    PAYLOAD,
                    NOW
            );
            case SHOP_MATERIAL_PURCHASE -> {
                repository.addGuildStock(
                        "miner", List.of(new ItemAmount(Material.OAK_LOG, 2)), NOW.minusSeconds(1));
                repository.prepareShopMaterialPurchaseReceipt(
                        operationId,
                        playerId,
                        "miner",
                        Material.OAK_LOG,
                        2,
                        1,
                        Material.DIAMOND,
                        1,
                        PAYLOAD,
                        NOW
                );
            }
            case SHOP_POTION_PURCHASE -> {
                repository.addGuildPotionStock(
                        "miner",
                        List.of(new ai.epic.guilds.domain.PotionStockEntry(
                                Material.POTION,
                                org.bukkit.potion.PotionType.HEALING,
                                2
                        )),
                        NOW.minusSeconds(1)
                );
                repository.prepareShopPotionPurchaseReceipt(
                        operationId,
                        playerId,
                        "miner",
                        Material.POTION,
                        org.bukkit.potion.PotionType.HEALING,
                        2,
                        1,
                        Material.DIAMOND,
                        1,
                        PAYLOAD,
                        NOW
                );
            }
        }
        return operationId;
    }

    private Player player(UUID playerId, boolean failSave) {
        return player(playerId, failSave, new AtomicInteger());
    }

    private Player player(UUID playerId, boolean failSave, AtomicInteger saveCalls) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "saveData" -> {
                        saveCalls.incrementAndGet();
                        if (failSave) {
                            throw new IllegalStateException("injected player save failure");
                        }
                        yield null;
                    }
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "AtomicSavePlayer[" + playerId + "]";
                    default -> throw new AssertionError(
                            "Unexpected Player#" + method.getName());
                }
        );
    }
}

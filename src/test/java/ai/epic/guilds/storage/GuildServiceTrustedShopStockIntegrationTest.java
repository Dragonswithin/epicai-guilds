package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.MannequinDefinition;
import ai.epic.guilds.domain.PotionStockEntry;
import ai.epic.guilds.service.GuildService;
import java.io.File;
import java.lang.reflect.Field;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Covers trusted shop stock mutations through {@code GuildService} and a real repository: a
 * committed lookup returns the stored snapshot without preflight, and a lost acknowledgement
 * retries as a replay with one preflight and one callback.
 */
class GuildServiceTrustedShopStockIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-07-13T23:30:00Z");

    @TempDir
    File tempDir;

    private GuildRepository repository;
    private GuildService service;

    @BeforeEach
    void openService() {
        repository = new GuildRepository();
        repository.open(tempDir);
        service = new GuildService(
                repository,
                new MessageService(),
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
        service.setCatalog(catalog());
        service.setEconomy(ai.epic.guilds.economy.TestEconomy.seedEconomy());
    }

    @AfterEach
    void closeRepository() {
        repository.close();
    }

    @Test
    void committedLookupBypassesPreflightAndReturnsTheExactStoredSnapshot() {
        UUID operationId = UUID.randomUUID();
        String callerFingerprint = "stable-stock-intent";
        AtomicInteger preflights = new AtomicInteger();
        AtomicReference<GuildService.TrustedResult<GuildService.TrustedShopStock>> applied =
                new AtomicReference<>();

        service.trustedAddShopStock(
                operationId,
                callerFingerprint,
                "miner",
                List.of(new ItemAmount(Material.STONE, 5)),
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 2)),
                () -> {
                    preflights.incrementAndGet();
                    return true;
                },
                applied::set
        );
        assertThat(applied.get().success()).isTrue();
        assertThat(applied.get().code()).isEqualTo("ok");
        assertThat(preflights).hasValue(1);

        repository.mutateGuildShopStock(
                GuildRepository.ShopStockBatchAction.ADD,
                "miner",
                List.of(new ItemAmount(Material.GOLD_INGOT, 7)),
                List.of(),
                NOW.plusSeconds(1)
        );
        AtomicReference<GuildService.TrustedResult<GuildService.TrustedShopStock>> replay =
                new AtomicReference<>();
        service.trustedAddShopStock(
                operationId,
                callerFingerprint,
                "miner",
                List.of(new ItemAmount(Material.STONE, 5)),
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 2)),
                () -> {
                    throw new AssertionError("committed replay must bypass cancellable preflight");
                },
                replay::set
        );

        assertThat(replay.get().success()).isTrue();
        assertThat(replay.get().code()).isEqualTo("replayed");
        assertThat(replay.get().value()).isEqualTo(applied.get().value());
        assertThat(replay.get().value().materials())
                .containsExactlyInAnyOrderEntriesOf(Map.of(Material.STONE, 5));
        assertThat(repository.guildStock("miner"))
                .containsEntry(Material.STONE, 5)
                .containsEntry(Material.GOLD_INGOT, 7);

        AtomicReference<GuildService.TrustedResult<GuildService.TrustedShopStock>> conflict =
                new AtomicReference<>();
        service.trustedAddShopStock(
                operationId,
                "different-stock-intent",
                "miner",
                List.of(new ItemAmount(Material.STONE, 5)),
                List.of(),
                () -> {
                    throw new AssertionError("operation conflict must bypass cancellable preflight");
                },
                conflict::set
        );
        assertThat(conflict.get().success()).isFalse();
        assertThat(conflict.get().code()).isEqualTo("operation_id_conflict");
        assertThat(preflights).hasValue(1);
    }

    @Test
    void oneShotLostAcknowledgementRetriesAsReplayWithOnePreflightAndOneCallback() {
        UUID operationId = UUID.randomUUID();
        String callerFingerprint = "lost-ack-stock-intent";
        AtomicInteger injected = new AtomicInteger();
        repository.setTrustedMutationFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.TrustedMutationCheckpoint.SHOP_STOCK_AFTER_COMMIT
                    && injected.getAndIncrement() == 0) {
                throw new SQLException("injected one-shot lost acknowledgement");
            }
        });
        AtomicInteger preflights = new AtomicInteger();
        AtomicInteger callbacks = new AtomicInteger();
        AtomicReference<GuildService.TrustedResult<GuildService.TrustedShopStock>> result =
                new AtomicReference<>();

        service.trustedAddShopStock(
                operationId,
                callerFingerprint,
                "miner",
                List.of(new ItemAmount(Material.STONE, 3)),
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 1)),
                () -> {
                    preflights.incrementAndGet();
                    return true;
                },
                response -> {
                    callbacks.incrementAndGet();
                    result.set(response);
                }
        );

        assertThat(injected).hasValue(2);
        assertThat(preflights).hasValue(1);
        assertThat(callbacks).hasValue(1);
        assertThat(result.get().success()).isTrue();
        assertThat(result.get().code()).isEqualTo("ok");
        assertThat(repository.guildStock("miner")).containsEntry(Material.STONE, 3);
        assertThat(repository.guildPotionStock("miner")).containsExactly(
                new PotionStockEntry(Material.POTION, PotionType.HEALING, 1));
        assertThat(repository.trustedShopStockOperation(
                operationId, callerFingerprint).outcome())
                .isEqualTo(TrustedShopStockMutationResult.Outcome.REPLAYED);
    }

    @Test
    @SuppressWarnings("unchecked")
    void overlappingSameOperationIsRejectedBeforePreflightOrStorageMutation() throws Exception {
        UUID operationId = UUID.randomUUID();
        Field inProgressField = GuildService.class.getDeclaredField(
                "trustedStockOperationsInProgress");
        inProgressField.setAccessible(true);
        Set<UUID> inProgress = (Set<UUID>) inProgressField.get(service);
        inProgress.add(operationId);
        AtomicInteger preflights = new AtomicInteger();
        AtomicReference<GuildService.TrustedResult<GuildService.TrustedShopStock>> result =
                new AtomicReference<>();

        service.trustedAddShopStock(
                operationId,
                "overlap-stock-intent",
                "miner",
                List.of(new ItemAmount(Material.STONE, 1)),
                List.of(),
                () -> {
                    preflights.incrementAndGet();
                    return true;
                },
                result::set
        );

        assertThat(preflights).hasValue(0);
        assertThat(result.get().success()).isFalse();
        assertThat(result.get().code()).isEqualTo("mutation_in_progress");
        assertThat(repository.guildStock("miner")).isEmpty();
        assertThat(repository.trustedShopStockOperation(
                operationId, "overlap-stock-intent").outcome())
                .isEqualTo(TrustedShopStockMutationResult.Outcome.NOT_FOUND);
        inProgress.remove(operationId);
    }

    private GuildCatalog catalog() {
        GuildDefinition guild = new GuildDefinition(
                "miner",
                "Mining",
                "Miner",
                Material.DIAMOND_PICKAXE,
                Map.of(1, 0, 2, 800, 3, 5_000, 4, 18_500, 5, 50_000),
                List.of(),
                List.of(),
                List.of(),
                Map.of(),
                java.util.Set.of(),
                java.util.Set.of(),
                List.of(),
                new MannequinDefinition(
                        "Leader",
                        "",
                        "",
                        null,
                        org.bukkit.profile.PlayerTextures.SkinModel.CLASSIC,
                        null,
                        Map.of()
                )
        );
        return new GuildCatalog(
                Map.of("miner", guild),
                4,
                Duration.ofHours(24),
                4.5,
                Duration.ofSeconds(30),
                true,
                true,
                Duration.ofSeconds(5),
                List.of(2, 4, 6, 8),
                5,
                0.5D,
                Material.DIAMOND
        );
    }
}

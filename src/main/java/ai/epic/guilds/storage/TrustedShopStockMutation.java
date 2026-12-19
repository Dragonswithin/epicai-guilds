package ai.epic.guilds.storage;

import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.PotionStockEntry;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * One caller-owned, idempotent request to mutate trusted Guild Shop stock.
 * The opaque caller fingerprint binds an operation UUID to the integration
 * which created it; the repository additionally fingerprints the full request.
 */
public record TrustedShopStockMutation(
        UUID operationId,
        String callerFingerprint,
        GuildRepository.ShopStockBatchAction action,
        String guildId,
        List<ItemAmount> materials,
        List<PotionStockEntry> potions,
        Instant changedAt
) {
    public TrustedShopStockMutation {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(changedAt, "changedAt");
        if (callerFingerprint == null || callerFingerprint.isBlank()) {
            throw new IllegalArgumentException("callerFingerprint cannot be blank");
        }
        if (action == GuildRepository.ShopStockBatchAction.CLEAR_ALL) {
            if (guildId != null) {
                throw new IllegalArgumentException("clear-all stock mutations cannot target one guild");
            }
        } else {
            if (guildId == null || guildId.isBlank()) {
                throw new IllegalArgumentException("guildId cannot be blank");
            }
            guildId = guildId.trim().toLowerCase(Locale.ROOT);
        }
        materials = List.copyOf(materials == null ? List.of() : materials);
        potions = List.copyOf(potions == null ? List.of() : potions);
        if ((action == GuildRepository.ShopStockBatchAction.CLEAR_GUILD
                || action == GuildRepository.ShopStockBatchAction.CLEAR_ALL)
                && (!materials.isEmpty() || !potions.isEmpty())) {
            throw new IllegalArgumentException("clear stock mutations cannot carry stock entries");
        }
    }
}

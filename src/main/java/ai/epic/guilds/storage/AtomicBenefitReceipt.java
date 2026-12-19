package ai.epic.guilds.storage;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable durable hand-off for Kit, Boost, and Guild Shop mutations that
 * cross between SQLite and player data.
 */
public record AtomicBenefitReceipt(
        UUID operationId,
        long playerSequence,
        Kind kind,
        State state,
        UUID playerId,
        String guildId,
        String subject,
        String variant,
        String requestFingerprint,
        byte[] payload,
        int requiredLevel,
        long kitCooldownSeconds,
        LocalDate boostDate,
        int boostMaxUses,
        int shopQuantity,
        int shopPrice,
        String shopCurrency,
        Integer resultCount,
        boolean playerDataAmbiguous,
        Instant preparedAt,
        Instant applyingAt,
        Instant appliedAt,
        Instant committedAt,
        Instant recoveringAt,
        Instant settledAt,
        Instant cancelledAt
) {
    public AtomicBenefitReceipt {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(playerId, "playerId");
        requireText(guildId, "guildId");
        requireText(subject, "subject");
        if (variant != null) {
            requireText(variant, "variant");
        }
        requireText(requestFingerprint, "requestFingerprint");
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(preparedAt, "preparedAt");

        if (playerSequence <= 0L) {
            throw new IllegalArgumentException("playerSequence must be positive");
        }
        if (payload.length == 0) {
            throw new IllegalArgumentException("payload must not be empty");
        }
        payload = payload.clone();
        if (requiredLevel < 0) {
            throw new IllegalArgumentException("requiredLevel must not be negative");
        }
        if (kitCooldownSeconds < 0L) {
            throw new IllegalArgumentException("kitCooldownSeconds must not be negative");
        }
        if (boostMaxUses < 0) {
            throw new IllegalArgumentException("boostMaxUses must not be negative");
        }
        if (shopQuantity < 0) {
            throw new IllegalArgumentException("shopQuantity must not be negative");
        }
        if (shopPrice < 0) {
            throw new IllegalArgumentException("shopPrice must not be negative");
        }
        if (shopCurrency != null) {
            requireText(shopCurrency, "shopCurrency");
        }
        if (resultCount != null && resultCount < 0) {
            throw new IllegalArgumentException("resultCount must not be negative");
        }

        validateKindFields(
                kind,
                kitCooldownSeconds,
                boostDate,
                boostMaxUses,
                shopQuantity,
                shopPrice,
                shopCurrency
        );
        validateStateTimestamps(
                state,
                applyingAt,
                appliedAt,
                committedAt,
                recoveringAt,
                settledAt,
                cancelledAt
        );
        validateTimestampOrder(
                preparedAt,
                applyingAt,
                appliedAt,
                committedAt,
                recoveringAt,
                settledAt,
                cancelledAt
        );
        if ((resultCount != null) != (committedAt != null)) {
            throw new IllegalArgumentException(
                    "resultCount must be present if and only if committedAt is present");
        }
    }

    @Override
    public byte[] payload() {
        return payload.clone();
    }

    public boolean terminal() {
        return state == State.SETTLED || state == State.CANCELLED;
    }

    public boolean shopOperation() {
        return kind == Kind.SHOP_MATERIAL_PURCHASE || kind == Kind.SHOP_POTION_PURCHASE;
    }

    @Override
    public boolean equals(Object candidate) {
        if (this == candidate) {
            return true;
        }
        if (!(candidate instanceof AtomicBenefitReceipt other)) {
            return false;
        }
        return playerSequence == other.playerSequence
                && requiredLevel == other.requiredLevel
                && kitCooldownSeconds == other.kitCooldownSeconds
                && boostMaxUses == other.boostMaxUses
                && shopQuantity == other.shopQuantity
                && shopPrice == other.shopPrice
                && operationId.equals(other.operationId)
                && kind == other.kind
                && state == other.state
                && playerId.equals(other.playerId)
                && guildId.equals(other.guildId)
                && subject.equals(other.subject)
                && Objects.equals(variant, other.variant)
                && requestFingerprint.equals(other.requestFingerprint)
                && Arrays.equals(payload, other.payload)
                && Objects.equals(boostDate, other.boostDate)
                && Objects.equals(shopCurrency, other.shopCurrency)
                && Objects.equals(resultCount, other.resultCount)
                && playerDataAmbiguous == other.playerDataAmbiguous
                && preparedAt.equals(other.preparedAt)
                && Objects.equals(applyingAt, other.applyingAt)
                && Objects.equals(appliedAt, other.appliedAt)
                && Objects.equals(committedAt, other.committedAt)
                && Objects.equals(recoveringAt, other.recoveringAt)
                && Objects.equals(settledAt, other.settledAt)
                && Objects.equals(cancelledAt, other.cancelledAt);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(
                operationId,
                playerSequence,
                kind,
                state,
                playerId,
                guildId,
                subject,
                variant,
                requestFingerprint,
                requiredLevel,
                kitCooldownSeconds,
                boostDate,
                boostMaxUses,
                shopQuantity,
                shopPrice,
                shopCurrency,
                resultCount,
                playerDataAmbiguous,
                preparedAt,
                applyingAt,
                appliedAt,
                committedAt,
                recoveringAt,
                settledAt,
                cancelledAt
        );
        return 31 * result + Arrays.hashCode(payload);
    }

    private static void validateKindFields(
            Kind kind,
            long kitCooldownSeconds,
            LocalDate boostDate,
            int boostMaxUses,
            int shopQuantity,
            int shopPrice,
            String shopCurrency
    ) {
        switch (kind) {
            case KIT_CLAIM -> {
                requireNoBoostFields(boostDate, boostMaxUses);
                requireNoShopFields(shopQuantity, shopPrice, shopCurrency);
            }
            case BOOST_USE -> {
                if (kitCooldownSeconds != 0L) {
                    throw new IllegalArgumentException("Boost receipts cannot carry a Kit cooldown");
                }
                if (boostDate == null || boostMaxUses <= 0) {
                    throw new IllegalArgumentException("Boost receipts require a date and positive use limit");
                }
                requireNoShopFields(shopQuantity, shopPrice, shopCurrency);
            }
            case SHOP_MATERIAL_PURCHASE, SHOP_POTION_PURCHASE -> {
                if (kitCooldownSeconds != 0L) {
                    throw new IllegalArgumentException("Shop receipts cannot carry a Kit cooldown");
                }
                requireNoBoostFields(boostDate, boostMaxUses);
                if (shopQuantity <= 0 || shopPrice <= 0 || shopCurrency == null) {
                    throw new IllegalArgumentException("Shop receipts require quantity, price, and currency");
                }
            }
        }
    }

    private static void requireNoBoostFields(LocalDate boostDate, int boostMaxUses) {
        if (boostDate != null || boostMaxUses != 0) {
            throw new IllegalArgumentException("Non-Boost receipts cannot carry Boost limits");
        }
    }

    private static void requireNoShopFields(int shopQuantity, int shopPrice, String shopCurrency) {
        if (shopQuantity != 0 || shopPrice != 0 || shopCurrency != null) {
            throw new IllegalArgumentException("Non-Shop receipts cannot carry Shop fields");
        }
    }

    private static void validateStateTimestamps(
            State state,
            Instant applyingAt,
            Instant appliedAt,
            Instant committedAt,
            Instant recoveringAt,
            Instant settledAt,
            Instant cancelledAt
    ) {
        switch (state) {
            case PREPARED -> requireTimestampPattern(
                    applyingAt, appliedAt, committedAt, recoveringAt, settledAt, cancelledAt,
                    false, false, false, false, false, false
            );
            case APPLYING -> requireTimestampPattern(
                    applyingAt, appliedAt, committedAt, recoveringAt, settledAt, cancelledAt,
                    true, false, false, false, false, false
            );
            case APPLIED -> {
                requirePresent(applyingAt, "APPLIED requires applyingAt");
                requirePresent(appliedAt, "APPLIED requires appliedAt");
                requireAbsent(committedAt, "APPLIED cannot have committedAt");
                requireAbsent(settledAt, "APPLIED cannot have settledAt");
                requireAbsent(cancelledAt, "APPLIED cannot have cancelledAt");
            }
            case COMMITTED -> {
                requirePresent(applyingAt, "COMMITTED requires applyingAt");
                requirePresent(appliedAt, "COMMITTED requires appliedAt");
                requirePresent(committedAt, "COMMITTED requires committedAt");
                requireAbsent(settledAt, "COMMITTED cannot have settledAt");
                requireAbsent(cancelledAt, "COMMITTED cannot have cancelledAt");
            }
            case RECOVERING -> {
                requirePresent(applyingAt, "RECOVERING requires applyingAt");
                requirePresent(appliedAt, "RECOVERING requires appliedAt");
                requirePresent(recoveringAt, "RECOVERING requires recoveringAt");
                requireAbsent(settledAt, "RECOVERING cannot have settledAt");
                requireAbsent(cancelledAt, "RECOVERING cannot have cancelledAt");
            }
            case SETTLED -> {
                requirePresent(applyingAt, "SETTLED requires applyingAt");
                requirePresent(appliedAt, "SETTLED requires appliedAt");
                requirePresent(committedAt, "SETTLED requires committedAt");
                requirePresent(settledAt, "SETTLED requires settledAt");
                requireAbsent(cancelledAt, "SETTLED cannot have cancelledAt");
            }
            case CANCELLED -> {
                requireAbsent(appliedAt, "CANCELLED cannot have appliedAt");
                requireAbsent(committedAt, "CANCELLED cannot have committedAt");
                requireAbsent(recoveringAt, "CANCELLED cannot have recoveringAt");
                requireAbsent(settledAt, "CANCELLED cannot have settledAt");
                requirePresent(cancelledAt, "CANCELLED requires cancelledAt");
            }
        }
    }

    private static void requireTimestampPattern(
            Instant applyingAt,
            Instant appliedAt,
            Instant committedAt,
            Instant recoveringAt,
            Instant settledAt,
            Instant cancelledAt,
            boolean hasApplying,
            boolean hasApplied,
            boolean hasCommitted,
            boolean hasRecovering,
            boolean hasSettled,
            boolean hasCancelled
    ) {
        if ((applyingAt != null) != hasApplying
                || (appliedAt != null) != hasApplied
                || (committedAt != null) != hasCommitted
                || (recoveringAt != null) != hasRecovering
                || (settledAt != null) != hasSettled
                || (cancelledAt != null) != hasCancelled) {
            throw new IllegalArgumentException("receipt state timestamps are inconsistent");
        }
    }

    private static void validateTimestampOrder(
            Instant preparedAt,
            Instant applyingAt,
            Instant appliedAt,
            Instant committedAt,
            Instant recoveringAt,
            Instant settledAt,
            Instant cancelledAt
    ) {
        requireNotBefore(applyingAt, preparedAt, "applyingAt");
        requireNotBefore(appliedAt, applyingAt, "appliedAt");
        requireNotBefore(committedAt, appliedAt, "committedAt");
        requireNotBefore(recoveringAt, appliedAt, "recoveringAt");
        requireNotBefore(settledAt, committedAt, "settledAt");
        requireNotBefore(settledAt, recoveringAt, "settledAt");
        requireNotBefore(cancelledAt, applyingAt == null ? preparedAt : applyingAt, "cancelledAt");
    }

    private static void requireNotBefore(Instant candidate, Instant boundary, String field) {
        if (candidate != null && boundary != null && candidate.isBefore(boundary)) {
            throw new IllegalArgumentException(field + " cannot precede its prior lifecycle timestamp");
        }
    }

    private static void requirePresent(Object value, String message) {
        if (value == null) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void requireAbsent(Object value, String message) {
        if (value != null) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    public enum Kind {
        KIT_CLAIM,
        BOOST_USE,
        SHOP_MATERIAL_PURCHASE,
        SHOP_POTION_PURCHASE
    }

    public enum State {
        PREPARED,
        APPLYING,
        APPLIED,
        COMMITTED,
        RECOVERING,
        SETTLED,
        CANCELLED
    }
}

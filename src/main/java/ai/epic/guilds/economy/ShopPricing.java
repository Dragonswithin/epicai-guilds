package ai.epic.guilds.economy;

import ai.epic.core.api.economy.EconomySnapshot;
import ai.epic.core.api.economy.ValueEntry;
import ai.epic.core.api.economy.ValueKey;
import ai.epic.guilds.domain.GuildDefinition;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;

/**
 * A guild shop's prices for one decision, worked out from one EpicAI-Core economy snapshot: what
 * the goods and the shop currency are worth (Core's catalog and movement) and the four settings
 * that scale a shop price (Core's {@code economy.factors.guilds.*}). Guilds keeps the rule itself:
 * which goods a guild trades, the stock discount, the member discount and how an offer is rounded
 * to whole items.
 *
 * <p>A price per item, in currency items, is the goods' value divided by the currency's value
 * ({@code value(item) [+ value(potion effect)] / value(currency)}), divided by
 * {@code 1 + stockStacks / stock-discount-step-stacks}, times {@code (100 - member-discount-percent)
 * / 100} for a member, and never below {@code 1 / (stackSize x lowest-price-stacks-per-currency)}.
 * Goods the guild does not trade, or that Core's catalog lacks, are worth
 * {@code default-value-per-stack} a stack. With Core's movement off and its shipped factors every
 * price equals the one Guilds charged from its own table before the move, as shown in testing on
 * 2026-11-14; {@code ShopPricingTest} covers the rule itself.
 *
 * <p>Immutable and thread-safe: build one per decision (one shop page, one purchase, one operator
 * read) so that a decision never mixes two snapshots. Item stack sizes are the caller's, read
 * from Paper.
 */
public final class ShopPricing {
    /** Core factor: value of one stack of goods the catalog or the guild lacks. */
    public static final String DEFAULT_VALUE_PER_STACK = "guilds.default-value-per-stack";
    /** Core factor: every this many stacks in stock make the goods one step cheaper. */
    public static final String STOCK_DISCOUNT_STEP_STACKS = "guilds.stock-discount-step-stacks";
    /** Core factor: a shop never sells more than this many stacks for one currency item. */
    public static final String LOWEST_PRICE_STACKS_PER_CURRENCY = "guilds.lowest-price-stacks-per-currency";
    /** Core factor: percent off for a member of the same guild. */
    public static final String MEMBER_DISCOUNT_PERCENT = "guilds.member-discount-percent";

    private static final String POTION_EFFECT_PREFIX = "epicai:potion_effect/";

    private final EconomySnapshot snapshot;
    private final Material currency;
    private final double currencyValue;
    private final double defaultValuePerStack;
    private final double stockDiscountStepStacks;
    private final double lowestPriceStacksPerCurrency;
    private final double memberDiscountPercent;

    private ShopPricing(
            EconomySnapshot snapshot,
            Material currency,
            double currencyValue,
            double defaultValuePerStack,
            double stockDiscountStepStacks,
            double lowestPriceStacksPerCurrency,
            double memberDiscountPercent
    ) {
        this.snapshot = snapshot;
        this.currency = currency;
        this.currencyValue = currencyValue;
        this.defaultValuePerStack = defaultValuePerStack;
        this.stockDiscountStepStacks = stockDiscountStepStacks;
        this.lowestPriceStacksPerCurrency = lowestPriceStacksPerCurrency;
        this.memberDiscountPercent = memberDiscountPercent;
    }

    /**
     * Reads one snapshot for shop pricing in one currency.
     *
     * @param snapshot Core's economy at this moment
     * @param currency the shop currency, Guilds' {@code settings.shop-currency}
     * @return the pricing, or empty with {@link #unavailableReason} naming why
     */
    public static Optional<ShopPricing> from(EconomySnapshot snapshot, Material currency) {
        if (unavailableReason(snapshot, currency) != null) {
            return Optional.empty();
        }
        return Optional.of(new ShopPricing(
                snapshot,
                currency,
                snapshot.value(itemKey(currency)).getAsDouble(),
                snapshot.factor(DEFAULT_VALUE_PER_STACK).getAsDouble(),
                snapshot.factor(STOCK_DISCOUNT_STEP_STACKS).getAsDouble(),
                snapshot.factor(LOWEST_PRICE_STACKS_PER_CURRENCY).getAsDouble(),
                snapshot.factor(MEMBER_DISCOUNT_PERCENT).getAsDouble()
        ));
    }

    /**
     * Why a snapshot cannot price a shop, or null when it can: the currency has no value, or a
     * factor is missing or out of the range a shop price needs. Core refuses such a configuration
     * at load, so this guards only against a Core that does not.
     *
     * @param snapshot Core's economy at this moment
     * @param currency the shop currency
     * @return a short machine-readable reason, or null
     */
    public static String unavailableReason(EconomySnapshot snapshot, Material currency) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(currency, "currency");
        OptionalDouble currencyValue = snapshot.value(itemKey(currency));
        if (currencyValue.isEmpty() || !(currencyValue.getAsDouble() > 0D)) {
            return "currency_unvalued:" + itemKey(currency).value();
        }
        if (!positive(snapshot.factor(DEFAULT_VALUE_PER_STACK))) {
            return "factor_missing:" + DEFAULT_VALUE_PER_STACK;
        }
        if (!positive(snapshot.factor(STOCK_DISCOUNT_STEP_STACKS))) {
            return "factor_missing:" + STOCK_DISCOUNT_STEP_STACKS;
        }
        if (!positive(snapshot.factor(LOWEST_PRICE_STACKS_PER_CURRENCY))) {
            return "factor_missing:" + LOWEST_PRICE_STACKS_PER_CURRENCY;
        }
        OptionalDouble memberDiscount = snapshot.factor(MEMBER_DISCOUNT_PERCENT);
        if (memberDiscount.isEmpty() || memberDiscount.getAsDouble() < 0D || memberDiscount.getAsDouble() > 100D) {
            return "factor_missing:" + MEMBER_DISCOUNT_PERCENT;
        }
        return null;
    }

    /**
     * The economy key of an item.
     *
     * @param material the item
     * @return {@code minecraft:<item>}
     */
    public static ValueKey itemKey(Material material) {
        return new ValueKey(material.getKey().toString());
    }

    /**
     * The economy key of a potion effect, priced on top of its potion's form.
     *
     * @param potion the potion type
     * @return {@code epicai:potion_effect/<potion type, lower case>}
     */
    public static ValueKey potionEffectKey(PotionType potion) {
        return new ValueKey(POTION_EFFECT_PREFIX + potion.name().toLowerCase(Locale.ROOT));
    }

    /** @return the snapshot every price of this pricing comes from */
    public EconomySnapshot snapshot() {
        return snapshot;
    }

    /** @return the value of one currency item, which every price is divided by */
    public double currencyValue() {
        return currencyValue;
    }

    /** @return the currency every price is counted in */
    public Material currency() {
        return currency;
    }

    /**
     * The value of one item, as a guild prices it.
     *
     * @param material the item
     * @param traded whether the guild trades it (it is on the guild's shop list)
     * @param stackSize the item's maximum stack size, from Paper
     * @return Core's current value of one, or the default per stack divided by the stack size when
     *     the guild does not trade it or Core's catalog lacks it
     */
    public double itemValue(Material material, boolean traded, int stackSize) {
        OptionalDouble value = traded ? snapshot.value(itemKey(material)) : OptionalDouble.empty();
        return value.isPresent() ? value.getAsDouble() : defaultValuePerStack / stackSize;
    }

    /**
     * The value of one potion effect, priced on top of its potion's form.
     *
     * @param potion the potion type
     * @param traded whether the guild trades it (it is on the guild's potion-effect list)
     * @return Core's current value, or the default per stack when the guild does not trade it or
     *     Core's catalog lacks it (an effect counts as a stack of one)
     */
    public double potionEffectValue(PotionType potion, boolean traded) {
        OptionalDouble value = traded ? snapshot.value(potionEffectKey(potion)) : OptionalDouble.empty();
        return value.isPresent() ? value.getAsDouble() : defaultValuePerStack;
    }

    /**
     * The value of one item of a guild's shop stock: the item, plus its effect for a potion.
     *
     * @param guild the guild selling it, whose shop lists say what it trades
     * @param material the item
     * @param potion the potion type of a potion, or null
     * @param stackSize the item's maximum stack size, from Paper
     * @return the value of one, to price with {@link #offer}
     */
    public double goodsValue(GuildDefinition guild, Material material, PotionType potion, int stackSize) {
        double value = itemValue(material, guild.shopTrades().contains(material), stackSize);
        if (potion == null) {
            return value;
        }
        return value + potionEffectValue(potion, guild.potionTrades().contains(potion));
    }

    /**
     * The value of one full stack, for the Assignments and join costs Guilds generates from a
     * guild's shop list at configuration load (they follow moved values). It is the
     * item's own worth, {@code basePerStack x index}, counted in Core's unit: a money scale moves
     * shop prices, never the work (the miner guild lists the emerald, a money item).
     *
     * @param material the item
     * @return Core's base value of one stack times the item's index, or the default per stack when
     *     Core's catalog lacks it
     */
    public double stackValue(Material material) {
        return worth(itemKey(material));
    }

    /**
     * The worth of one potion effect, for generated potion Assignments: like {@link #stackValue},
     * {@code basePerStack x index} of a stack of one.
     *
     * @param potion the potion type
     * @return its worth, or the default per stack when Core's catalog lacks it
     */
    public double potionEffectStackValue(PotionType potion) {
        return worth(potionEffectKey(potion));
    }

    private double worth(ValueKey key) {
        Optional<ValueEntry> entry = snapshot.entry(key);
        return entry.map(found -> found.basePerStack() * found.index()).orElse(defaultValuePerStack);
    }

    /**
     * The price of one item in currency items, before rounding.
     *
     * @param goodsValue the value of one item ({@link #itemValue}, plus {@link #potionEffectValue}
     *     for a potion)
     * @param stackSize the item's maximum stack size, from Paper
     * @param stockAmount how many the guild holds
     * @param member whether the buyer is a member of the guild
     * @return currency items per item, at least the lowest price
     */
    public double pricePerItem(double goodsValue, int stackSize, int stockAmount, boolean member) {
        double stockStacks = Math.max(0, stockAmount) / (double) stackSize;
        double stockFactor = 1D + (stockStacks / stockDiscountStepStacks);
        double price = (goodsValue / currencyValue) / stockFactor;
        if (member) {
            price *= (100D - memberDiscountPercent) / 100D;
        }
        double minimum = 1D / (stackSize * lowestPriceStacksPerCurrency);
        return Math.max(minimum, price);
    }

    /**
     * Rounds a price to an offer of whole items, as the shop always has: at or below one currency
     * item per item it sells {@code floor(1 / price)} items for one, capped by the stock and by the
     * lowest price; above, one item for {@code ceil(price)} currency items.
     *
     * @param goodsValue the value of one item
     * @param stackSize the item's maximum stack size, from Paper
     * @param available how many the guild holds, the stock the offer is made from
     * @param member whether the buyer is a member of the guild
     * @return the offer, or empty when nothing is in stock
     */
    public Optional<Offer> offer(double goodsValue, int stackSize, int available, boolean member) {
        if (available <= 0) {
            return Optional.empty();
        }
        double pricePerItem = pricePerItem(goodsValue, stackSize, available, member);
        if (pricePerItem <= 1D) {
            int quantity = Math.max(1, (int) Math.floor(1D / pricePerItem));
            quantity = Math.min(quantity, available);
            quantity = Math.min(quantity, (int) Math.floor(stackSize * lowestPriceStacksPerCurrency));
            return Optional.of(new Offer(quantity, 1));
        }
        return Optional.of(new Offer(1, Math.max(1, (int) Math.ceil(pricePerItem))));
    }

    private static boolean positive(OptionalDouble value) {
        return value.isPresent() && value.getAsDouble() > 0D && Double.isFinite(value.getAsDouble());
    }

    /**
     * One shop offer.
     *
     * @param quantity how many items one purchase gives
     * @param price how many currency items it costs
     */
    public record Offer(int quantity, int price) {
    }
}

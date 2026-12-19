package ai.epic.guilds.service;

import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Minimal metadata-aware stack for server-free inventory-planner tests. */
final class AtomicPlannerTestStack extends ItemStack {
    private final Material material;
    private final String variant;
    private final int maximum;
    private int amount;

    AtomicPlannerTestStack(Material material, int amount) {
        this(material, amount, material.name().toLowerCase(), 64);
    }

    AtomicPlannerTestStack(Material material, int amount, String variant, int maximum) {
        this.material = Objects.requireNonNull(material, "material");
        this.variant = Objects.requireNonNull(variant, "variant");
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        if (maximum <= 0) {
            throw new IllegalArgumentException("maximum must be positive");
        }
        this.amount = amount;
        this.maximum = maximum;
    }

    String variant() {
        return variant;
    }

    @Override
    public Material getType() {
        return material;
    }

    @Override
    public int getAmount() {
        return amount;
    }

    @Override
    public void setAmount(int amount) {
        this.amount = amount;
    }

    @Override
    public int getMaxStackSize() {
        return maximum;
    }

    @Override
    public ItemMeta getItemMeta() {
        return null;
    }

    @Override
    public boolean isSimilar(ItemStack other) {
        return other instanceof AtomicPlannerTestStack stack
                && material == stack.material
                && variant.equals(stack.variant)
                && maximum == stack.maximum;
    }

    @Override
    public AtomicPlannerTestStack clone() {
        return new AtomicPlannerTestStack(material, amount, variant, maximum);
    }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof AtomicPlannerTestStack stack
                && material == stack.material
                && amount == stack.amount
                && variant.equals(stack.variant)
                && maximum == stack.maximum;
    }

    @Override
    public int hashCode() {
        return Objects.hash(material, amount, variant, maximum);
    }

    @Override
    public String toString() {
        return material + "{" + variant + "}x" + amount;
    }
}

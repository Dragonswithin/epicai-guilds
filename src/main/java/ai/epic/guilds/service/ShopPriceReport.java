package ai.epic.guilds.service;

import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.PotionStockEntry;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.economy.ShopPricing;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import org.bukkit.Material;

/**
 * The operator's plain-text read of what a guild's shop offers and what work Guilds generated for
 * it, for {@code /epicaiguilds shop offers <guild>} and {@code /epicaiguilds shop work <guild>}.
 * It lets an operator or an integration check compare prices and generated work across a change
 * without opening the shop screen.
 *
 * <p>One line per fact, in a fixed order and a fixed, parseable form:
 * <ul>
 *   <li>{@code OFFER <guild> material <MATERIAL> stack <n> stock <n> visitor <q> for <p> member
 *       <q> for <p> currency <CURRENCY>}, for every stocked material the shop would show, by name;</li>
 *   <li>{@code OFFER <guild> potion <MATERIAL>/<POTION_TYPE> stack 1 stock <n> ...} for every
 *       stocked potion, by form and type;</li>
 *   <li>{@code JOIN <guild> amount <n> materials <A,B,...>} for each join requirement, materials by
 *       name;</li>
 *   <li>{@code TASK <guild> <id> level <n> goal <n> xp <n> materials <A,...> potions <A,...>} for
 *       each generated delivery Assignment ({@code stock_} ids), in configuration order.</li>
 * </ul>
 * An offer is the shop's own: the same {@link ShopPricing} snapshot, goods value, stack size and
 * rounding the shop screen uses, for a visitor and for a member. Pure apart from the stack-size
 * function the caller gives (Paper's on a server).
 */
final class ShopPriceReport {
    private ShopPriceReport() {
    }

    /**
     * The shop's offers at the given stock.
     *
     * @param pricing one economy snapshot's pricing
     * @param guild the guild
     * @param stockable what the guild's shop may sell ({@link GuildStockRules#stockableMaterials})
     * @param materials material stock by material
     * @param potions potion stock
     * @param stackSize the maximum stack size of a material
     * @return one {@code OFFER} line per stocked item with an offer
     */
    static List<String> offers(
            ShopPricing pricing,
            GuildDefinition guild,
            Set<Material> stockable,
            Map<Material, Integer> materials,
            List<PotionStockEntry> potions,
            ToIntFunction<Material> stackSize
    ) {
        List<String> lines = new ArrayList<>();
        materials.entrySet().stream()
                .filter(entry -> stockable.contains(entry.getKey()))
                .sorted(Map.Entry.comparingByKey(Comparator.comparing(Material::name)))
                .forEach(entry -> line(pricing, guild, entry.getKey(), null, entry.getValue(),
                        stackSize.applyAsInt(entry.getKey()))
                        .ifPresent(offer -> lines.add("OFFER " + guild.id() + " material " + entry.getKey().name()
                                + offer)));
        potions.stream()
                .sorted(Comparator.comparing((PotionStockEntry entry) -> entry.material().name())
                        .thenComparing(entry -> entry.potionType().name()))
                .forEach(entry -> line(pricing, guild, entry.material(), entry.potionType(), entry.amount(),
                        stackSize.applyAsInt(entry.material()))
                        .ifPresent(offer -> lines.add("OFFER " + guild.id() + " potion " + entry.material().name()
                                + "/" + entry.potionType().name() + offer)));
        return lines;
    }

    /**
     * The guild's join requirements and generated delivery Assignments.
     *
     * @param guild the guild
     * @return {@code JOIN} lines, then {@code TASK} lines
     */
    static List<String> work(GuildDefinition guild) {
        List<String> lines = new ArrayList<>();
        guild.joinRequirements().forEach(requirement -> lines.add("JOIN " + guild.id()
                + " amount " + requirement.amount()
                + " materials " + names(requirement.materials().stream().map(Material::name).toList())));
        for (TaskDefinition task : guild.tasks()) {
            if (!task.id().startsWith("stock_")) {
                continue;
            }
            lines.add("TASK " + guild.id() + " " + task.id()
                    + " level " + task.minLevel()
                    + " goal " + task.goal()
                    + " xp " + task.xp()
                    + " materials " + names(task.materials().stream().map(Material::name).toList())
                    + " potions " + names(task.potions().stream().map(Enum::name).toList()));
        }
        return lines;
    }

    private static Optional<String> line(
            ShopPricing pricing,
            GuildDefinition guild,
            Material material,
            org.bukkit.potion.PotionType potion,
            int stock,
            int stackSize
    ) {
        int size = Math.max(1, stackSize);
        double goodsValue = pricing.goodsValue(guild, material, potion, size);
        Optional<ShopPricing.Offer> visitor = pricing.offer(goodsValue, size, stock, false);
        Optional<ShopPricing.Offer> member = pricing.offer(goodsValue, size, stock, true);
        if (visitor.isEmpty() || member.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(" stack " + size + " stock " + stock
                + " visitor " + visitor.get().quantity() + " for " + visitor.get().price()
                + " member " + member.get().quantity() + " for " + member.get().price()
                + " currency " + pricing.currency().name());
    }

    private static String names(List<String> names) {
        return names.isEmpty() ? "-" : names.stream().sorted().collect(Collectors.joining(","));
    }
}

package ai.epic.guilds.domain;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/**
 * How much the Guild Shops have in stock, as far as clearing them is concerned: the number of
 * listings in each shop, and the purchase that keeps all of them from being cleared. A listing is one
 * kind of item with at least one in stock. {@code GuildRepository.shopListings} counts them.
 * Immutable.
 *
 * @param byGuild the number of listings by guild ID, in the order of the IDs. A shop without any is
 *     left out. A guild that {@code config.yml} no longer defines is in it, because its stock would go too
 * @param buyer the player whose unsettled purchase has stock reserved, or null when there is none
 */
public record GuildShopListings(Map<String, Integer> byGuild, String buyer) {
    public GuildShopListings {
        byGuild = Collections.unmodifiableMap(new TreeMap<>(byGuild));
    }

    /** The listings of all shops together. */
    public int total() {
        return byGuild.values().stream().mapToInt(Integer::intValue).sum();
    }

    /** Why the shops cannot be cleared now and what helps, or null when they can. */
    public String clearRefusal() {
        return buyer == null ? null : "A Guild Shop purchase of " + buyer + " is not settled and has stock reserved. "
                + "Guilds settles it when the purchase finishes, or when the player joins again.";
    }
}

package ai.epic.guilds.api.event;

import java.util.Objects;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.potion.PotionType;

/** Notification emitted only after a recoverable material or potion purchase commits. */
public final class GuildShopPurchaseCommittedEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final UUID operationId;
    private final Player player;
    private final String guildId;
    private final Material material;
    private final PotionType potionType;
    private final int quantity;
    private final Material currency;
    private final int price;
    private final String source;

    public GuildShopPurchaseCommittedEvent(
            UUID operationId,
            Player player,
            String guildId,
            Material material,
            PotionType potionType,
            int quantity,
            Material currency,
            int price,
            String source
    ) {
        this.operationId = Objects.requireNonNull(operationId, "operationId");
        this.player = Objects.requireNonNull(player, "player");
        this.guildId = Objects.requireNonNull(guildId, "guildId");
        this.material = Objects.requireNonNull(material, "material");
        this.potionType = potionType;
        if (quantity <= 0 || price <= 0) {
            throw new IllegalArgumentException("quantity and price must be positive");
        }
        this.quantity = quantity;
        this.currency = Objects.requireNonNull(currency, "currency");
        this.price = price;
        this.source = source == null ? "" : source;
    }

    public UUID operationId() {
        return operationId;
    }

    public Player player() {
        return player;
    }

    public String guildId() {
        return guildId;
    }

    public Material material() {
        return material;
    }

    public PotionType potionType() {
        return potionType;
    }

    public int quantity() {
        return quantity;
    }

    public Material currency() {
        return currency;
    }

    public int price() {
        return price;
    }

    public String source() {
        return source;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}

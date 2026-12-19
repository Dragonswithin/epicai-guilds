package ai.epic.guilds.service;

import java.util.UUID;

public final class KitPackageHolder extends BaseInventoryHolder {
    private final UUID ownerUuid;
    private final String guildId;
    private final String kitId;
    private final String kitName;
    private final int returnSlot;
    private final boolean returnOffHand;

    public KitPackageHolder(
            UUID ownerUuid,
            String guildId,
            String kitId,
            String kitName,
            int returnSlot,
            boolean returnOffHand
    ) {
        this.ownerUuid = ownerUuid;
        this.guildId = guildId;
        this.kitId = kitId;
        this.kitName = kitName;
        this.returnSlot = returnSlot;
        this.returnOffHand = returnOffHand;
    }

    public UUID ownerUuid() {
        return ownerUuid;
    }

    public String guildId() {
        return guildId;
    }

    public String kitId() {
        return kitId;
    }

    public String kitName() {
        return kitName;
    }

    public int returnSlot() {
        return returnSlot;
    }

    public boolean returnOffHand() {
        return returnOffHand;
    }
}

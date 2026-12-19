package ai.epic.guilds.service;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

abstract class BaseInventoryHolder implements InventoryHolder {
    private Inventory inventory;

    public void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}

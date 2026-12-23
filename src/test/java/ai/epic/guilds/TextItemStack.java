package ai.epic.guilds;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * An item stack for tests without a server that keeps its material, amount, name and lore, so that a
 * test can read what a menu shows. It is what {@code new ItemStack(Material)} holds under
 * {@link TestRegistryAccess}. Everything else that is set on its {@link ItemMeta} is lost, and as on a
 * server a changed meta counts only after {@link #setItemMeta}.
 */
final class TextItemStack extends ItemStack {
    static final int MAXIMUM = 64;

    private final Material material;
    private int amount;
    private Map<String, Object> text = Map.of();

    TextItemStack(Material material, int amount) {
        this.material = Objects.requireNonNull(material, "material");
        this.amount = amount;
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
        return MAXIMUM;
    }

    @Override
    public boolean hasItemMeta() {
        return !text.isEmpty();
    }

    @Override
    public ItemMeta getItemMeta() {
        Map<String, Object> edited = new HashMap<>(text);
        return (ItemMeta) Proxy.newProxyInstance(ItemMeta.class.getClassLoader(), new Class<?>[] {ItemMeta.class},
                (self, method, arguments) -> switch (method.getName()) {
                    case "displayName", "lore" -> arguments == null
                            ? edited.get(method.getName())
                            : edited.put(method.getName(), arguments[0]);
                    case "hasDisplayName" -> edited.containsKey("displayName");
                    case "hasLore" -> edited.containsKey("lore");
                    case "clone" -> self;
                    case "equals" -> self == arguments[0];
                    case "hashCode" -> System.identityHashCode(self);
                    case "toString" -> edited.toString();
                    default -> method.getReturnType() == boolean.class ? (Object) false
                            : method.getReturnType() == int.class ? (Object) 0
                            : null;
                });
    }

    @Override
    public boolean setItemMeta(ItemMeta meta) {
        text = textOf(meta);
        return true;
    }

    private static Map<String, Object> textOf(ItemMeta meta) {
        Map<String, Object> text = new HashMap<>();
        if (meta != null && meta.displayName() != null) {
            text.put("displayName", meta.displayName());
        }
        if (meta != null && meta.lore() != null) {
            text.put("lore", List.copyOf(meta.lore()));
        }
        return text;
    }

    @Override
    public boolean isSimilar(ItemStack other) {
        return other != null && other.getType() == material;
    }

    @Override
    public TextItemStack clone() {
        TextItemStack copy = new TextItemStack(material, amount);
        copy.text = text;
        return copy;
    }

    /** Also equals an {@link ItemStack} of Bukkit's own class that holds an equal one of these. */
    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof ItemStack stack && material == stack.getType()
                && amount == stack.getAmount() && text.equals(textOf(stack.getItemMeta()));
    }

    @Override
    public int hashCode() {
        return Objects.hash(material, amount, text);
    }

    @Override
    public String toString() {
        Object name = text.get("displayName");
        return amount + " " + material + (name == null ? ""
                : " \"" + PlainTextComponentSerializer.plainText().serialize((Component) name) + "\"");
    }
}

package ai.epic.guilds;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.bukkit.Color;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.inventory.ItemType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionEffectTypeCategory;

/**
 * Paper's registries for tests without a server. Paper looks for them as a service, and the test
 * resources name this class, so every test has them and none installs anything. That matters beyond
 * one test: {@code org.bukkit.Registry} asks once, when it is loaded, and without an answer it and
 * classes such as {@code Sound} stay broken for all later tests of the process.
 *
 * <p>A sound, a potion effect and an item exist for every key that is asked for, and
 * {@code new ItemStack(Material)} holds a {@link TextItemStack}. All other registries are empty, so
 * no material is a block and every enchantment constant is null.
 *
 * <p>Creating a registry or a value can load the Bukkit class that asks for it, which then asks
 * again from inside the first call. So nothing is created before it is asked for, and the value that
 * was stored first is the one that everybody gets. Safe for any thread.
 */
public final class TestRegistryAccess implements RegistryAccess {
    private final Values effects = new Values(TestPotionEffectType::new);
    private final Values sounds = new Values(TestRegistryAccess::sound);
    private final Values items = new Values(TestRegistryAccess::item);
    private final Values nothing = new Values(key -> null);

    @Override
    public <T extends Keyed> Registry<T> getRegistry(Class<T> type) {
        return (type == PotionEffectType.class ? effects
                : type == Sound.class ? sounds
                : type == ItemType.class ? items
                : nothing).registry();
    }

    @Override
    public <T extends Keyed> Registry<T> getRegistry(RegistryKey<T> key) {
        return (key.equals(RegistryKey.MOB_EFFECT) ? effects
                : key.equals(RegistryKey.SOUND_EVENT) ? sounds
                : key.equals(RegistryKey.ITEM) ? items
                : nothing).registry();
    }

    private static Sound sound(NamespacedKey key) {
        return proxy(Sound.class, (self, method, arguments) -> switch (method.getName()) {
            case "getKey", "key" -> key;
            case "name" -> key.getKey().toUpperCase(Locale.ROOT);
            case "compareTo" -> self == arguments[0] ? 0 : -1;
            case "equals" -> self == arguments[0];
            case "hashCode" -> key.hashCode();
            case "toString" -> key.asString();
            default -> none(method);
        });
    }

    private static ItemType item(NamespacedKey key) {
        Material material = Material.matchMaterial(key.asString());
        return material == null ? null : proxy(ItemType.Typed.class, (self, method, arguments) -> switch (method.getName()) {
            case "getKey", "key" -> key;
            case "asMaterial" -> material;
            case "createItemStack" -> new TextItemStack(material,
                    arguments != null && arguments[0] instanceof Integer amount ? amount : 1);
            case "getMaxStackSize" -> TextItemStack.MAXIMUM;
            case "equals" -> self == arguments[0];
            case "hashCode" -> key.hashCode();
            case "toString" -> key.asString();
            default -> none(method);
        });
    }

    private static <T> T proxy(Class<T> type, InvocationHandler answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, answers));
    }

    /** What a method answers that has nothing to say here: null, false or zero. */
    private static Object none(Method method) {
        Class<?> type = method.getReturnType();
        return type == boolean.class ? (Object) false
                : type == int.class ? (Object) 0
                : type == short.class ? (Object) (short) 0
                : type == float.class ? (Object) 0F
                : null;
    }

    /** The values of one registry, each created when it is asked for. */
    private static final class Values {
        private final Map<NamespacedKey, Keyed> known = new ConcurrentHashMap<>();
        private final Function<NamespacedKey, Keyed> create;

        private Values(Function<NamespacedKey, Keyed> create) {
            this.create = create;
        }

        @SuppressWarnings("unchecked")
        private <T extends Keyed> Registry<T> registry() {
            return (Registry<T>) proxy(Registry.class, (self, method, arguments) -> switch (method.getName()) {
                case "get", "getOrThrow", "match" -> value(arguments[0]);
                case "getKey" -> ((Keyed) arguments[0]).getKey();
                case "iterator" -> known.values().iterator();
                case "stream" -> known.values().stream();
                case "keyStream" -> known.keySet().stream();
                case "size" -> known.size();
                case "getTags" -> List.of();
                case "equals" -> self == arguments[0];
                case "hashCode" -> System.identityHashCode(self);
                case "toString" -> "registry of " + known.size() + " values";
                default -> none(method);
            });
        }

        private Keyed value(Object asked) {
            NamespacedKey key = asked instanceof NamespacedKey named ? named
                    : asked == null ? null : NamespacedKey.fromString(asked.toString());
            if (key == null) {
                return null;
            }
            Keyed existing = known.get(key);
            if (existing != null) {
                return existing;
            }
            Keyed created = create.apply(key);
            if (created == null) {
                return null;
            }
            Keyed first = known.putIfAbsent(key, created);
            return first == null ? created : first;
        }
    }

    /** A potion effect with its key and no influence on anything. */
    private static final class TestPotionEffectType extends PotionEffectType {
        private final NamespacedKey key;

        private TestPotionEffectType(NamespacedKey key) {
            this.key = key;
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }

        @Override
        public PotionEffect createEffect(int duration, int amplifier) {
            return new PotionEffect(this, duration, amplifier);
        }

        @Override
        public boolean isInstant() {
            return false;
        }

        @Override
        public PotionEffectTypeCategory getCategory() {
            return PotionEffectTypeCategory.BENEFICIAL;
        }

        @Override
        public Color getColor() {
            return Color.fromRGB(217, 192, 67);
        }

        @Override
        public double getDurationModifier() {
            return 1D;
        }

        @Override
        public int getId() {
            return 0;
        }

        @Override
        public String getName() {
            return key.getKey().toUpperCase(Locale.ROOT);
        }

        @Override
        public String getTranslationKey() {
            return "effect." + key.getNamespace() + "." + key.getKey();
        }

        @Override
        public String translationKey() {
            return getTranslationKey();
        }

        @Override
        public Map<Attribute, AttributeModifier> getEffectAttributes() {
            return Map.of();
        }

        @Override
        public double getAttributeModifierAmount(Attribute attribute, int effectAmplifier) {
            return 0D;
        }

        @Override
        public Category getEffectCategory() {
            return Category.BENEFICIAL;
        }
    }
}

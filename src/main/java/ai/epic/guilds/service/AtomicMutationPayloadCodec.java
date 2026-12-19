package ai.epic.guilds.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;

/** Versioned binary payload helpers for durable cross-boundary mutations. */
public final class AtomicMutationPayloadCodec {
    private static final int POTION_EFFECT_VERSION = 1;
    private static final ItemArrayCodec PAPER_ITEM_ARRAY_CODEC = new ItemArrayCodec() {
        @Override
        public byte[] encode(ItemStack[] items) {
            return ItemStack.serializeItemsAsBytes(items);
        }

        @Override
        public ItemStack[] decode(byte[] payload) {
            return ItemStack.deserializeItemsFromBytes(payload);
        }
    };

    private AtomicMutationPayloadCodec() {
    }

    /** Encodes exact item stacks using Paper's versioned item-array NBT format. */
    public static byte[] encodeItemStacks(List<ItemStack> items) {
        return encodeItemStacks(items, PAPER_ITEM_ARRAY_CODEC);
    }

    /** Decodes exact item stacks using Paper's versioned item-array NBT format. */
    public static List<ItemStack> decodeItemStacks(byte[] payload) {
        return decodeItemStacks(payload, PAPER_ITEM_ARRAY_CODEC);
    }

    static byte[] encodeItemStacks(List<ItemStack> items, ItemArrayCodec codec) {
        Objects.requireNonNull(items, "items");
        Objects.requireNonNull(codec, "codec");
        ItemStack[] exactItems = new ItemStack[items.size()];
        for (int index = 0; index < items.size(); index++) {
            ItemStack item = Objects.requireNonNull(items.get(index), "item");
            if (isEmpty(item)) {
                throw new IllegalArgumentException("item payload cannot contain empty stacks");
            }
            exactItems[index] = item.clone();
        }
        return codec.encode(exactItems).clone();
    }

    static List<ItemStack> decodeItemStacks(byte[] payload, ItemArrayCodec codec) {
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(codec, "codec");
        ItemStack[] decoded = Objects.requireNonNull(codec.decode(payload.clone()), "decoded items");
        List<ItemStack> exactItems = new ArrayList<>(decoded.length);
        for (ItemStack item : decoded) {
            if (isEmpty(item)) {
                throw new IllegalArgumentException("item payload contains an empty stack");
            }
            exactItems.add(item.clone());
        }
        return List.copyOf(exactItems);
    }

    /** Encodes one exact effect description independently of Bukkit registry state. */
    public static byte[] encodePotionEffect(PotionEffectSpec effect) {
        Objects.requireNonNull(effect, "effect");
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeByte(POTION_EFFECT_VERSION);
            output.writeUTF(effect.typeKey().asString());
            output.writeInt(effect.durationTicks());
            output.writeInt(effect.amplifier());
            output.writeBoolean(effect.ambient());
            output.writeBoolean(effect.particles());
            output.writeBoolean(effect.icon());
            output.flush();
            return bytes.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("failed to encode potion effect", exception);
        }
    }

    /** Decodes one exact, versioned effect description. */
    public static PotionEffectSpec decodePotionEffect(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
            int version = input.readUnsignedByte();
            if (version != POTION_EFFECT_VERSION) {
                throw new IllegalArgumentException("unsupported potion effect payload version: " + version);
            }
            NamespacedKey typeKey = NamespacedKey.fromString(input.readUTF());
            if (typeKey == null) {
                throw new IllegalArgumentException("invalid potion effect type key");
            }
            PotionEffectSpec effect = new PotionEffectSpec(
                    typeKey,
                    input.readInt(),
                    input.readInt(),
                    input.readBoolean(),
                    input.readBoolean(),
                    input.readBoolean()
            );
            if (input.read() != -1) {
                throw new IllegalArgumentException("trailing bytes in potion effect payload");
            }
            return effect;
        } catch (EOFException exception) {
            throw new IllegalArgumentException("truncated potion effect payload", exception);
        } catch (IOException exception) {
            throw new IllegalArgumentException("invalid potion effect payload", exception);
        }
    }

    private static boolean isEmpty(ItemStack stack) {
        if (stack == null || stack.getAmount() <= 0) {
            return true;
        }
        Material material = stack.getType();
        return material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR;
    }

    interface ItemArrayCodec {
        byte[] encode(ItemStack[] items);

        ItemStack[] decode(byte[] payload);
    }

    /** Exact effect fields persisted for Boost application and replay. */
    public record PotionEffectSpec(
            NamespacedKey typeKey,
            int durationTicks,
            int amplifier,
            boolean ambient,
            boolean particles,
            boolean icon
    ) {
        public PotionEffectSpec {
            Objects.requireNonNull(typeKey, "typeKey");
            if (durationTicks <= 0) {
                throw new IllegalArgumentException("duration ticks must be positive");
            }
            if (amplifier < 0) {
                throw new IllegalArgumentException("amplifier cannot be negative");
            }
        }
    }
}

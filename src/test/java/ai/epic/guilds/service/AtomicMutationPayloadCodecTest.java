package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.service.AtomicMutationPayloadCodec.ItemArrayCodec;
import ai.epic.guilds.service.AtomicMutationPayloadCodec.PotionEffectSpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class AtomicMutationPayloadCodecTest {
    @Test
    void papersItemArrayFormatRoundTripsAnEmptyExactListWithoutAServer() {
        byte[] payload = AtomicMutationPayloadCodec.encodeItemStacks(List.of());

        assertThat(AtomicMutationPayloadCodec.decodeItemStacks(payload)).isEmpty();
    }

    @Test
    void exactItemRoundTripPreservesMaterialAmountMetadataAndStackLimit() {
        List<ItemStack> items = List.of(
                new AtomicPlannerTestStack(Material.DIAMOND, 7, "named-kit-item", 64),
                new AtomicPlannerTestStack(Material.POTION, 3, "long-swiftness", 16)
        );
        ItemArrayCodec codec = new TestItemArrayCodec();

        byte[] payload = AtomicMutationPayloadCodec.encodeItemStacks(items, codec);
        List<ItemStack> decoded = AtomicMutationPayloadCodec.decodeItemStacks(payload, codec);

        assertThat(decoded).containsExactlyElementsOf(items);
        decoded.getFirst().setAmount(50);
        assertThat(items.getFirst().getAmount()).isEqualTo(7);
    }

    @Test
    void rejectsEmptyExactRewardEntries() {
        assertThatThrownBy(() -> AtomicMutationPayloadCodec.encodeItemStacks(
                java.util.Arrays.asList((ItemStack) null),
                new TestItemArrayCodec()
        )).isInstanceOf(NullPointerException.class);
    }

    @Test
    void potionEffectSpecRoundTripsEveryFieldExactly() {
        PotionEffectSpec effect = new PotionEffectSpec(
                NamespacedKey.minecraft("speed"),
                3_600,
                2,
                true,
                false,
                true
        );

        byte[] payload = AtomicMutationPayloadCodec.encodePotionEffect(effect);

        assertThat(AtomicMutationPayloadCodec.decodePotionEffect(payload)).isEqualTo(effect);
    }

    @Test
    void potionDecoderRejectsUnsupportedTruncatedAndTrailingPayloads() {
        assertThatThrownBy(() -> AtomicMutationPayloadCodec.decodePotionEffect(new byte[] {2}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unsupported");
        assertThatThrownBy(() -> AtomicMutationPayloadCodec.decodePotionEffect(new byte[] {1}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("truncated");

        byte[] valid = AtomicMutationPayloadCodec.encodePotionEffect(new PotionEffectSpec(
                NamespacedKey.minecraft("haste"), 20, 0, false, true, true));
        byte[] trailing = java.util.Arrays.copyOf(valid, valid.length + 1);
        assertThatThrownBy(() -> AtomicMutationPayloadCodec.decodePotionEffect(trailing))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("trailing");
    }

    private static final class TestItemArrayCodec implements ItemArrayCodec {
        @Override
        public byte[] encode(ItemStack[] items) {
            try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    DataOutputStream output = new DataOutputStream(bytes)) {
                output.writeInt(items.length);
                for (ItemStack item : items) {
                    AtomicPlannerTestStack stack = (AtomicPlannerTestStack) item;
                    output.writeUTF(stack.getType().name());
                    output.writeInt(stack.getAmount());
                    output.writeUTF(stack.variant());
                    output.writeInt(stack.getMaxStackSize());
                }
                return bytes.toByteArray();
            } catch (IOException exception) {
                throw new IllegalStateException(exception);
            }
        }

        @Override
        public ItemStack[] decode(byte[] payload) {
            try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
                ItemStack[] items = new ItemStack[input.readInt()];
                for (int index = 0; index < items.length; index++) {
                    items[index] = new AtomicPlannerTestStack(
                            Material.valueOf(input.readUTF()),
                            input.readInt(),
                            input.readUTF(),
                            input.readInt()
                    );
                }
                return items;
            } catch (IOException exception) {
                throw new IllegalArgumentException(exception);
            }
        }
    }
}

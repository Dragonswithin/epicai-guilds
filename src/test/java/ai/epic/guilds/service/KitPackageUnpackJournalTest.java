package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class KitPackageUnpackJournalTest {
    @Test
    void roundTripsShortVersionedOperationMarker() {
        UUID operationId = UUID.randomUUID();

        byte[] marker = KitPackageUnpackJournal.encodeMarker(operationId);

        assertThat(marker).hasSize(Integer.BYTES + (Long.BYTES * 2));
        assertThat(KitPackageUnpackJournal.decodeMarker(marker)).isEqualTo(operationId);
        assertThatThrownBy(() -> KitPackageUnpackJournal.decodeMarker(
                java.util.Arrays.copyOf(marker, marker.length - 1)))
                .isInstanceOf(IllegalArgumentException.class);
        byte[] wrongVersion = marker.clone();
        wrongVersion[Integer.BYTES - 1] = 2;
        assertThatThrownBy(() -> KitPackageUnpackJournal.decodeMarker(wrongVersion))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void snapshotCodecIsDefensiveAndSizeChecked() {
        MemoryCodec codec = new MemoryCodec();
        ItemStack[] contents = {stack(Material.CHEST, 1), null};

        byte[] payload = KitPackageUnpackJournal.encodeSnapshot(contents, codec);
        contents[0].setAmount(9);
        ItemStack[] decoded = KitPackageUnpackJournal.decodeSnapshot(payload, codec);

        assertThat(decoded[0].getAmount()).isEqualTo(1);
        decoded[0].setAmount(7);
        assertThat(KitPackageUnpackJournal.decodeSnapshot(payload, codec)[0].getAmount())
                .isEqualTo(1);
        assertThatThrownBy(() -> KitPackageUnpackJournal.encodeSnapshot(
                new ItemStack[0], codec)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void roundTripsExactOriginalAndPlannedSlotSnapshots() {
        UUID operationId = UUID.randomUUID();
        ItemStack[] original = {
                stack(Material.CHEST, 1), null, stack(Material.STONE, 9)
        };
        ItemStack[] planned = {
                stack(Material.DIAMOND, 2), null, stack(Material.STONE, 9)
        };
        MemoryCodec codec = new MemoryCodec();

        byte[] payload = KitPackageUnpackJournal.encode(
                operationId, original, planned, codec);
        KitPackageUnpackJournal.Entry decoded =
                KitPackageUnpackJournal.decode(payload, codec);

        assertThat(decoded.operationId()).isEqualTo(operationId);
        assertThat(decoded.original()).containsExactly(original);
        assertThat(decoded.planned()).containsExactly(planned);
        original[0].setAmount(17);
        planned[0].setAmount(18);
        assertThat(decoded.original()[0].getAmount()).isEqualTo(1);
        assertThat(decoded.planned()[0].getAmount()).isEqualTo(2);
    }

    @Test
    void exactComparisonRejectsPartialOrMetadataDrift() {
        ItemStack[] expected = {
                stack(Material.CHEST, 1), stack(Material.DIAMOND, 2)
        };
        ItemStack[] partial = cloneContents(expected);
        partial[1].setAmount(1);

        assertThat(KitPackageUnpackJournal.sameContents(expected, cloneContents(expected))).isTrue();
        assertThat(KitPackageUnpackJournal.sameContents(expected, partial)).isFalse();
        assertThat(KitPackageUnpackJournal.sameContents(expected, new ItemStack[3])).isFalse();
        assertThat(KitPackageUnpackJournal.sameContents(
                new ItemStack[] {stack(Material.AIR, 1)}, new ItemStack[] {null})).isTrue();
        assertThat(KitPackageUnpackJournal.sameContents(
                new ItemStack[] {stack(Material.CAVE_AIR, 1)}, new ItemStack[] {null})).isTrue();
        assertThat(KitPackageUnpackJournal.sameContents(
                new ItemStack[] {stack(Material.VOID_AIR, 1)}, new ItemStack[] {null})).isTrue();
    }

    @Test
    void rejectsTruncatedTrailingOrMismatchedSnapshots() {
        MemoryCodec codec = new MemoryCodec();
        byte[] payload = KitPackageUnpackJournal.encode(
                UUID.randomUUID(),
                new ItemStack[] {stack(Material.CHEST, 1)},
                new ItemStack[] {stack(Material.DIAMOND, 1)},
                codec
        );
        byte[] truncated = java.util.Arrays.copyOf(payload, payload.length - 1);
        byte[] trailing = java.util.Arrays.copyOf(payload, payload.length + 1);

        assertThatThrownBy(() -> KitPackageUnpackJournal.decode(truncated, codec))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KitPackageUnpackJournal.decode(trailing, codec))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KitPackageUnpackJournal.encode(
                UUID.randomUUID(),
                new ItemStack[] {stack(Material.CHEST, 1)},
                new ItemStack[] {stack(Material.DIAMOND, 1), null},
                codec
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsTruncatedEmbeddedPayloadBeforeInvokingCodec() {
        AtomicInteger decodeCalls = new AtomicInteger();
        KitPackageUnpackJournal.ItemArrayCodec tolerantCodec =
                new KitPackageUnpackJournal.ItemArrayCodec() {
                    @Override
                    public byte[] encode(ItemStack[] items) {
                        return new byte[] {1, 2, 3, 4};
                    }

                    @Override
                    public ItemStack[] decode(byte[] payload) {
                        decodeCalls.incrementAndGet();
                        return new ItemStack[] {stack(Material.STONE, 1)};
                    }
                };
        byte[] payload = KitPackageUnpackJournal.encode(
                UUID.randomUUID(),
                new ItemStack[] {stack(Material.CHEST, 1)},
                new ItemStack[] {stack(Material.DIAMOND, 1)},
                tolerantCodec
        );
        byte[] truncated = java.util.Arrays.copyOf(payload, payload.length - 1);

        assertThatThrownBy(() -> KitPackageUnpackJournal.decode(truncated, tolerantCodec))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("truncated");
        assertThat(decodeCalls).hasValue(0);
    }

    private static AtomicPlannerTestStack stack(Material material, int amount) {
        return new AtomicPlannerTestStack(material, amount);
    }

    private static ItemStack[] cloneContents(ItemStack[] contents) {
        ItemStack[] copy = new ItemStack[contents.length];
        for (int slot = 0; slot < contents.length; slot++) {
            copy[slot] = contents[slot] == null ? null : contents[slot].clone();
        }
        return copy;
    }

    private static final class MemoryCodec implements KitPackageUnpackJournal.ItemArrayCodec {
        private final AtomicInteger nextId = new AtomicInteger();
        private final Map<Integer, ItemStack[]> values = new HashMap<>();

        @Override
        public byte[] encode(ItemStack[] items) {
            int id = nextId.incrementAndGet();
            values.put(id, cloneContents(items));
            return ByteBuffer.allocate(Integer.BYTES).putInt(id).array();
        }

        @Override
        public ItemStack[] decode(byte[] payload) {
            if (payload.length != Integer.BYTES) {
                throw new IllegalArgumentException("invalid test payload");
            }
            ItemStack[] value = values.get(ByteBuffer.wrap(payload).getInt());
            if (value == null) {
                throw new IllegalArgumentException("unknown test payload");
            }
            return cloneContents(value);
        }
    }
}

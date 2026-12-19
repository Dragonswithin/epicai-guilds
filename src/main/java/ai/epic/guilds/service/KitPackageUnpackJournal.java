package ai.epic.guilds.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.Objects;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** Versioned player-data journal for one exact Kit-package inventory write. */
final class KitPackageUnpackJournal {
    private static final int VERSION = 1;
    private static final int MARKER_BYTES = Integer.BYTES + (Long.BYTES * 2);
    private static final int MAX_INVENTORY_SLOTS = 256;
    private static final int MAX_SERIALIZED_INVENTORY_BYTES = 1_048_576;
    private static final ItemArrayCodec PAPER_CODEC = new ItemArrayCodec() {
        @Override
        public byte[] encode(ItemStack[] items) {
            return ItemStack.serializeItemsAsBytes(items);
        }

        @Override
        public ItemStack[] decode(byte[] payload) {
            return ItemStack.deserializeItemsFromBytes(payload);
        }
    };

    private KitPackageUnpackJournal() {
    }

    static byte[] encode(UUID operationId, ItemStack[] original, ItemStack[] planned) {
        return encode(operationId, original, planned, PAPER_CODEC);
    }

    static Entry decode(byte[] payload) {
        return decode(payload, PAPER_CODEC);
    }

    static byte[] encodeMarker(UUID operationId) {
        Objects.requireNonNull(operationId, "operationId");
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream(MARKER_BYTES);
                DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeInt(VERSION);
            output.writeLong(operationId.getMostSignificantBits());
            output.writeLong(operationId.getLeastSignificantBits());
            output.flush();
            return bytes.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("could not encode Kit-package unpack marker", ex);
        }
    }

    static UUID decodeMarker(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        if (payload.length != MARKER_BYTES) {
            throw new IllegalArgumentException("invalid Kit-package unpack marker length");
        }
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
            int version = input.readInt();
            if (version != VERSION) {
                throw new IllegalArgumentException(
                        "unsupported Kit-package unpack marker version: " + version);
            }
            return new UUID(input.readLong(), input.readLong());
        } catch (IOException ex) {
            throw new IllegalArgumentException("invalid Kit-package unpack marker", ex);
        }
    }

    static byte[] encodeSnapshot(ItemStack[] contents) {
        return encodeSnapshot(contents, PAPER_CODEC);
    }

    static ItemStack[] decodeSnapshot(byte[] payload) {
        return decodeSnapshot(payload, PAPER_CODEC);
    }

    static byte[] encodeSnapshot(ItemStack[] contents, ItemArrayCodec codec) {
        validateSnapshot(contents);
        Objects.requireNonNull(codec, "codec");
        byte[] payload = Objects.requireNonNull(
                codec.encode(cloneContents(contents)), "encoded inventory snapshot");
        validatePayloadLength(payload.length);
        return payload.clone();
    }

    static ItemStack[] decodeSnapshot(byte[] payload, ItemArrayCodec codec) {
        Objects.requireNonNull(payload, "payload");
        validatePayloadLength(payload.length);
        Objects.requireNonNull(codec, "codec");
        ItemStack[] contents = Objects.requireNonNull(
                codec.decode(payload.clone()), "decoded inventory snapshot");
        validateSnapshot(contents);
        return cloneContents(contents);
    }

    static byte[] encode(
            UUID operationId,
            ItemStack[] original,
            ItemStack[] planned,
            ItemArrayCodec codec
    ) {
        Objects.requireNonNull(operationId, "operationId");
        validateSnapshots(original, planned);
        Objects.requireNonNull(codec, "codec");
        byte[] originalBytes = Objects.requireNonNull(
                codec.encode(cloneContents(original)), "encoded original inventory");
        byte[] plannedBytes = Objects.requireNonNull(
                codec.encode(cloneContents(planned)), "encoded planned inventory");
        validatePayloadLength(originalBytes.length);
        validatePayloadLength(plannedBytes.length);

        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeInt(VERSION);
            output.writeLong(operationId.getMostSignificantBits());
            output.writeLong(operationId.getLeastSignificantBits());
            output.writeInt(originalBytes.length);
            output.write(originalBytes);
            output.writeInt(plannedBytes.length);
            output.write(plannedBytes);
            output.flush();
            return bytes.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("could not encode Kit-package unpack journal", ex);
        }
    }

    static Entry decode(byte[] payload, ItemArrayCodec codec) {
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(codec, "codec");
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
            int version = input.readInt();
            if (version != VERSION) {
                throw new IllegalArgumentException(
                        "unsupported Kit-package unpack journal version: " + version);
            }
            UUID operationId = new UUID(input.readLong(), input.readLong());
            byte[] originalBytes = readPayload(input);
            byte[] plannedBytes = readPayload(input);
            if (input.read() != -1) {
                throw new IllegalArgumentException("trailing Kit-package unpack journal bytes");
            }
            ItemStack[] original = Objects.requireNonNull(
                    codec.decode(originalBytes), "decoded original inventory");
            ItemStack[] planned = Objects.requireNonNull(
                    codec.decode(plannedBytes), "decoded planned inventory");
            validateSnapshots(original, planned);
            return new Entry(operationId, original, planned);
        } catch (EOFException ex) {
            throw new IllegalArgumentException("truncated Kit-package unpack journal", ex);
        } catch (IOException ex) {
            throw new IllegalArgumentException("invalid Kit-package unpack journal", ex);
        }
    }

    static boolean sameContents(ItemStack[] expected, ItemStack[] actual) {
        if (expected == null || actual == null || expected.length != actual.length) {
            return false;
        }
        for (int slot = 0; slot < expected.length; slot++) {
            ItemStack left = expected[slot];
            ItemStack right = actual[slot];
            if (empty(left) && empty(right)) {
                continue;
            }
            if (empty(left) || empty(right) || !left.equals(right)) {
                return false;
            }
        }
        return true;
    }

    private static int readPayloadLength(DataInputStream input) throws IOException {
        int length = input.readInt();
        validatePayloadLength(length);
        return length;
    }

    private static byte[] readPayload(DataInputStream input) throws IOException {
        int expectedLength = readPayloadLength(input);
        byte[] payload = input.readNBytes(expectedLength);
        if (payload.length != expectedLength) {
            throw new EOFException("truncated serialized inventory payload");
        }
        return payload;
    }

    private static void validatePayloadLength(int length) {
        if (length <= 0 || length > MAX_SERIALIZED_INVENTORY_BYTES) {
            throw new IllegalArgumentException("invalid serialized inventory length: " + length);
        }
    }

    private static void validateSnapshots(ItemStack[] original, ItemStack[] planned) {
        validateSnapshot(original);
        validateSnapshot(planned);
        if (original.length != planned.length) {
            throw new IllegalArgumentException("Kit-package inventory snapshots must have one equal valid size");
        }
    }

    private static void validateSnapshot(ItemStack[] contents) {
        Objects.requireNonNull(contents, "contents");
        if (contents.length == 0 || contents.length > MAX_INVENTORY_SLOTS) {
            throw new IllegalArgumentException("Kit-package inventory snapshot has an invalid size");
        }
    }

    private static ItemStack[] cloneContents(ItemStack[] contents) {
        ItemStack[] copy = new ItemStack[contents.length];
        for (int slot = 0; slot < contents.length; slot++) {
            copy[slot] = contents[slot] == null ? null : contents[slot].clone();
        }
        return copy;
    }

    private static boolean empty(ItemStack stack) {
        if (stack == null || stack.getAmount() <= 0) {
            return true;
        }
        Material type = stack.getType();
        return type == Material.AIR
                || type == Material.CAVE_AIR
                || type == Material.VOID_AIR;
    }

    record Entry(UUID operationId, ItemStack[] original, ItemStack[] planned) {
        Entry {
            Objects.requireNonNull(operationId, "operationId");
            validateSnapshots(original, planned);
            original = cloneContents(original);
            planned = cloneContents(planned);
        }

        @Override
        public ItemStack[] original() {
            return cloneContents(original);
        }

        @Override
        public ItemStack[] planned() {
            return cloneContents(planned);
        }
    }

    interface ItemArrayCodec {
        byte[] encode(ItemStack[] items);

        ItemStack[] decode(byte[] payload);
    }
}

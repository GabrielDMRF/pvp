package com.pvp.practice.arena;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.inventory.ItemStack;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

final class ArenaSnapshotCodec {
    private static final int MAGIC = 0x50565041;
    private static final int VERSION = 1;
    private static final int MAX_SNAPSHOT_BYTES = 128 * 1024 * 1024;
    private static final int MAX_BLOCK_DATA_BYTES = 16 * 1024;
    private static final int MAX_ITEM_BYTES = 2 * 1024 * 1024;

    BlockRecord capture(Block block) throws IOException {
        BlockState state = block.getState();
        byte[][] contents = null;
        if (state instanceof Container container) {
            ItemStack[] items = container.getSnapshotInventory().getContents();
            contents = new byte[items.length][];
            for (int i = 0; i < items.length; i++) {
                ItemStack item = items[i];
                if (item != null && !item.getType().isAir()) {
                    contents[i] = item.serializeAsBytes();
                    if (contents[i].length > MAX_ITEM_BYTES) {
                        throw new IOException("Container item exceeds snapshot size limit at "
                                + block.getX() + "," + block.getY() + "," + block.getZ());
                    }
                }
            }
        }
        return new BlockRecord(state.getBlockData().getAsString(), contents);
    }

    byte[] encode(Snapshot snapshot) throws IOException {
        validateEncodedSize(snapshot);
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed);
             DataOutputStream output = new DataOutputStream(gzip)) {
            output.writeInt(MAGIC);
            output.writeInt(VERSION);
            output.writeUTF(snapshot.worldId().toString());
            ArenaBounds bounds = snapshot.bounds();
            output.writeInt(bounds.minX());
            output.writeInt(bounds.minY());
            output.writeInt(bounds.minZ());
            output.writeInt(bounds.maxX());
            output.writeInt(bounds.maxY());
            output.writeInt(bounds.maxZ());
            output.writeInt(snapshot.blocks().size());
            for (BlockRecord block : snapshot.blocks()) {
                output.writeUTF(block.blockData());
                byte[][] items = block.containerItems();
                output.writeInt(items == null ? -1 : items.length);
                if (items != null) {
                    for (byte[] item : items) {
                        if (item == null) {
                            output.writeInt(-1);
                        } else {
                            output.writeInt(item.length);
                            output.write(item);
                        }
                    }
                }
            }
        }
        byte[] result = compressed.toByteArray();
        if (result.length == 0 || result.length > MAX_SNAPSHOT_BYTES) {
            throw new IOException("Compressed arena snapshot is outside the supported size");
        }
        return result;
    }

    private void validateEncodedSize(Snapshot snapshot) throws IOException {
        long encodedSize = 80L;
        for (int index = 0; index < snapshot.blocks().size(); index++) {
            BlockRecord block = snapshot.blocks().get(index);
            int blockDataSize = modifiedUtfLength(block.blockData());
            if (blockDataSize == 0 || blockDataSize > MAX_BLOCK_DATA_BYTES) {
                throw new IOException("Invalid block data size in arena snapshot at index " + index);
            }
            encodedSize += blockDataSize + 6L;
            byte[][] items = block.containerItems();
            if (items != null) {
                if (items.length > 256) {
                    throw new IOException("Container inventory exceeds the supported size");
                }
                encodedSize += 4L;
                for (byte[] item : items) {
                    encodedSize += 4L;
                    if (item != null) {
                        if (item.length > MAX_ITEM_BYTES) {
                            throw new IOException("Container item exceeds the snapshot size limit");
                        }
                        encodedSize += item.length;
                    }
                    if (encodedSize > MAX_SNAPSHOT_BYTES) {
                        throw new IOException("Uncompressed arena snapshot exceeds the supported size");
                    }
                }
            } else {
                encodedSize += 4L;
            }
            if (encodedSize > MAX_SNAPSHOT_BYTES) {
                throw new IOException("Uncompressed arena snapshot exceeds the supported size");
            }
        }
    }

    private int modifiedUtfLength(String value) throws IOException {
        if (value == null || value.isBlank()) {
            throw new IOException("Arena snapshot contains empty block data");
        }
        int length = 0;
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            length += character >= 0x0001 && character <= 0x007f ? 1
                    : character <= 0x07ff ? 2 : 3;
            if (length > MAX_BLOCK_DATA_BYTES) {
                return length;
            }
        }
        return length;
    }

    Snapshot decode(byte[] compressed, long maximumBlocks) throws IOException {
        if (compressed.length == 0 || compressed.length > MAX_SNAPSHOT_BYTES) {
            throw new IOException("Arena snapshot has an invalid compressed size");
        }
        try (DataInputStream input = new DataInputStream(
                new GZIPInputStream(new ByteArrayInputStream(compressed)))) {
            if (input.readInt() != MAGIC) {
                throw new IOException("Invalid arena snapshot signature");
            }
            int version = input.readInt();
            if (version != VERSION) {
                throw new IOException("Unsupported arena snapshot version: " + version);
            }
            UUID worldId = UUID.fromString(input.readUTF());
            ArenaBounds bounds = new ArenaBounds(input.readInt(), input.readInt(), input.readInt(),
                    input.readInt(), input.readInt(), input.readInt());
            long expectedCount = bounds.blockCount();
            int count = input.readInt();
            if (expectedCount > maximumBlocks || count != expectedCount) {
                throw new IOException("Arena snapshot block count does not match configured bounds");
            }

            List<BlockRecord> blocks = new ArrayList<>(count);
            long decodedSize = 80L;
            for (int index = 0; index < count; index++) {
                String blockData = input.readUTF();
                int blockDataSize = blockData.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                decodedSize += blockDataSize + 72L;
                if (decodedSize > MAX_SNAPSHOT_BYTES || blockData.isBlank()
                        || blockDataSize > MAX_BLOCK_DATA_BYTES) {
                    throw new IOException("Invalid block data in arena snapshot at index " + index);
                }
                int itemCount = input.readInt();
                if (itemCount < -1 || itemCount > 256) {
                    throw new IOException("Invalid container inventory size in arena snapshot");
                }
                byte[][] items = null;
                if (itemCount >= 0) {
                    decodedSize += 16L + itemCount * 8L;
                    if (decodedSize > MAX_SNAPSHOT_BYTES) {
                        throw new IOException("Arena snapshot expands beyond the supported size");
                    }
                    items = new byte[itemCount][];
                    for (int slot = 0; slot < itemCount; slot++) {
                        int itemLength = input.readInt();
                        if (itemLength == -1) {
                            continue;
                        }
                        decodedSize += itemLength + 16L;
                        if (itemLength < 0 || itemLength > MAX_ITEM_BYTES || decodedSize > MAX_SNAPSHOT_BYTES) {
                            throw new IOException("Invalid item data in arena snapshot");
                        }
                        items[slot] = input.readNBytes(itemLength);
                        if (items[slot].length != itemLength) {
                            throw new IOException("Truncated item data in arena snapshot");
                        }
                    }
                }
                blocks.add(new BlockRecord(blockData, items));
            }
            if (input.read() != -1) {
                throw new IOException("Arena snapshot contains unexpected trailing data");
            }
            return new Snapshot(worldId, bounds, List.copyOf(blocks));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Arena snapshot contains invalid identifiers or bounds", exception);
        }
    }

    void restoreBlock(World world, ArenaBounds bounds, int index, BlockRecord record) throws IOException {
        int width = bounds.maxX() - bounds.minX() + 1;
        int height = bounds.maxY() - bounds.minY() + 1;
        int x = bounds.minX() + index % width;
        int y = bounds.minY() + (index / width) % height;
        int z = bounds.minZ() + index / (width * height);
        Block block = world.getBlockAt(x, y, z);
        try {
            block.setBlockData(Bukkit.createBlockData(record.blockData()), false);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid block data at " + x + "," + y + "," + z, exception);
        }

        byte[][] itemData = record.containerItems();
        BlockState state = block.getState();
        if (itemData == null) {
            if (state instanceof Container) {
                throw new IOException("Expected non-container block at " + x + "," + y + "," + z);
            }
        } else {
            if (!(state instanceof Container container)) {
                throw new IOException("Expected container block at " + x + "," + y + "," + z);
            }
            ItemStack[] items = new ItemStack[itemData.length];
            for (int slot = 0; slot < itemData.length; slot++) {
                if (itemData[slot] != null) {
                    try {
                        items[slot] = ItemStack.deserializeBytes(itemData[slot]);
                    } catch (RuntimeException exception) {
                        throw new IOException("Invalid container item at " + x + "," + y + "," + z, exception);
                    }
                }
            }
            if (container.getSnapshotInventory().getSize() != items.length) {
                throw new IOException("Container size changed at " + x + "," + y + "," + z);
            }
            container.getSnapshotInventory().setContents(items);
            if (!container.update(true, false)) {
                throw new IOException("Could not write container state at " + x + "," + y + "," + z);
            }
            ItemStack[] restored = container.getSnapshotInventory().getContents();
            if (restored.length != items.length) {
                throw new IOException("Container verification failed at " + x + "," + y + "," + z);
            }
            for (int slot = 0; slot < items.length; slot++) {
                byte[] restoredBytes = restored[slot] == null || restored[slot].getType().isAir()
                        ? null
                        : restored[slot].serializeAsBytes();
                if (!Arrays.equals(itemData[slot], restoredBytes)) {
                    throw new IOException("Container item verification failed at " + x + "," + y + "," + z
                            + " slot " + slot);
                }
            }
        }
        if (!block.getBlockData().getAsString().equals(record.blockData())) {
            throw new IOException("Block verification failed at " + x + "," + y + "," + z);
        }
    }

    record Snapshot(UUID worldId, ArenaBounds bounds, List<BlockRecord> blocks) {
        Snapshot {
            blocks = List.copyOf(blocks);
            if (bounds.blockCount() != blocks.size()) {
                throw new IllegalArgumentException("Snapshot record count differs from region volume");
            }
        }
    }

    static final class BlockRecord {
        private final String blockData;
        private final byte[][] containerItems;

        BlockRecord(String blockData, byte[][] containerItems) {
            this.blockData = blockData;
            this.containerItems = cloneItems(containerItems);
        }

        String blockData() {
            return blockData;
        }

        byte[][] containerItems() {
            return cloneItems(containerItems);
        }

        private static byte[][] cloneItems(byte[][] items) {
            if (items == null) {
                return null;
            }
            byte[][] copy = new byte[items.length][];
            for (int i = 0; i < items.length; i++) {
                copy[i] = items[i] == null ? null : items[i].clone();
            }
            return copy;
        }
    }
}

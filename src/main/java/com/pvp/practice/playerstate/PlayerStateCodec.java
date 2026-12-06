package com.pvp.practice.playerstate;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.World;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class PlayerStateCodec {
    private static final int FORMAT_VERSION = 1;
    private static final int MAX_PAYLOAD_BYTES = 16 * 1024 * 1024;
    private static final int MAX_ITEM_BYTES = 2 * 1024 * 1024;

    public byte[] capture(Player player) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeInt(FORMAT_VERSION);
            writeItems(output, player.getInventory().getStorageContents());
            writeItems(output, player.getInventory().getArmorContents());
            writeItem(output, player.getInventory().getItemInOffHand());
            output.writeInt(player.getInventory().getHeldItemSlot());

            output.writeDouble(player.getHealth());
            output.writeInt(player.getFoodLevel());
            output.writeFloat(player.getSaturation());
            output.writeFloat(player.getExhaustion());
            output.writeInt(player.getTotalExperience());
            output.writeInt(player.getLevel());
            output.writeFloat(player.getExp());
            output.writeUTF(player.getGameMode().name());
            output.writeBoolean(player.getAllowFlight());
            output.writeBoolean(player.isFlying());
            output.writeFloat(player.getWalkSpeed());
            output.writeFloat(player.getFlySpeed());
            output.writeInt(player.getFireTicks());
            output.writeFloat(player.getFallDistance());

            List<PotionEffect> effects = new ArrayList<>(player.getActivePotionEffects());
            output.writeInt(effects.size());
            for (PotionEffect effect : effects) {
                output.writeUTF(effect.getType().getKey().toString());
                output.writeInt(effect.getDuration());
                output.writeInt(effect.getAmplifier());
                output.writeBoolean(effect.isAmbient());
                output.writeBoolean(effect.hasParticles());
                output.writeBoolean(effect.hasIcon());
            }

            Location location = player.getLocation();
            output.writeBoolean(location.getWorld() != null);
            if (location.getWorld() != null) {
                output.writeUTF(location.getWorld().getUID().toString());
                output.writeDouble(location.getX());
                output.writeDouble(location.getY());
                output.writeDouble(location.getZ());
                output.writeFloat(location.getYaw());
                output.writeFloat(location.getPitch());
            }
        }
        byte[] payload = bytes.toByteArray();
        if (payload.length > MAX_PAYLOAD_BYTES) {
            throw new IOException("Player state exceeds maximum supported size");
        }
        return payload;
    }

    public RestoreResult restore(Player player, byte[] payload) throws IOException {
        if (payload.length == 0 || payload.length > MAX_PAYLOAD_BYTES) {
            throw new IOException("Player state payload has an invalid size");
        }

        PlayerState state;
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
            int version = input.readInt();
            if (version != FORMAT_VERSION) {
                throw new IOException("Unsupported player state format version: " + version);
            }
            byte[][] storage = readItems(input, 36);
            byte[][] armor = readItems(input, 4);
            byte[] offhand = readItem(input);
            int heldSlot = input.readInt();

            double health = input.readDouble();
            int food = input.readInt();
            float saturation = input.readFloat();
            float exhaustion = input.readFloat();
            int totalExperience = input.readInt();
            int level = input.readInt();
            float experience = input.readFloat();
            GameMode gameMode;
            try {
                gameMode = GameMode.valueOf(input.readUTF());
            } catch (IllegalArgumentException exception) {
                throw new IOException("Invalid game mode in player state", exception);
            }
            boolean allowFlight = input.readBoolean();
            boolean flying = input.readBoolean();
            float walkSpeed = input.readFloat();
            float flySpeed = input.readFloat();
            int fireTicks = input.readInt();
            float fallDistance = input.readFloat();

            int effectCount = input.readInt();
            if (effectCount < 0 || effectCount > 256) {
                throw new IOException("Invalid potion effect count in player state: " + effectCount);
            }
            List<EffectState> effects = new ArrayList<>(effectCount);
            for (int i = 0; i < effectCount; i++) {
                String key = input.readUTF();
                int duration = input.readInt();
                int amplifier = input.readInt();
                boolean ambient = input.readBoolean();
                boolean particles = input.readBoolean();
                boolean icon = input.readBoolean();
                NamespacedKey effectKey = NamespacedKey.fromString(key);
                PotionEffectType type = effectKey == null
                        ? null
                        : RegistryAccess.registryAccess().getRegistry(RegistryKey.MOB_EFFECT).get(effectKey);
                if (type == null) {
                    throw new IOException("Unknown potion effect in player state: " + key);
                }
                effects.add(new EffectState(type, duration, amplifier, ambient, particles, icon));
            }

            SavedLocation location = null;
            if (input.readBoolean()) {
                location = new SavedLocation(
                        UUID.fromString(input.readUTF()),
                        input.readDouble(),
                        input.readDouble(),
                        input.readDouble(),
                        input.readFloat(),
                        input.readFloat());
            }
            if (input.available() != 0) {
                throw new IOException("Player state payload contains unexpected trailing data");
            }
            state = new PlayerState(storage, armor, offhand, heldSlot,
                    health, food, saturation, exhaustion, totalExperience, level, experience,
                    gameMode, allowFlight, flying, walkSpeed, flySpeed, fireTicks, fallDistance,
                    effects, location);
        } catch (RuntimeException exception) {
            throw new IOException("Could not decode player state", exception);
        }

        ItemStack[] storage = decodeItems(state.storage());
        ItemStack[] armor = decodeItems(state.armor());
        ItemStack offhand = decodeItem(state.offhand());
        player.getInventory().setStorageContents(storage);
        player.getInventory().setArmorContents(armor);
        player.getInventory().setItemInOffHand(offhand);
        if (state.heldSlot() >= 0 && state.heldSlot() < 9) {
            player.getInventory().setHeldItemSlot(state.heldSlot());
        }

        player.setGameMode(state.gameMode());
        player.setFoodLevel(Math.max(0, Math.min(20, state.food())));
        player.setSaturation(clamp(state.saturation(), 0.0f, 20.0f));
        player.setExhaustion(clamp(state.exhaustion(), 0.0f, 40.0f));
        player.setTotalExperience(Math.max(0, state.totalExperience()));
        player.setLevel(Math.max(0, state.level()));
        player.setExp(clamp(state.experience(), 0.0f, 1.0f));
        player.setAllowFlight(state.allowFlight());
        player.setFlying(state.allowFlight() && state.flying());
        player.setWalkSpeed(clamp(state.walkSpeed(), -1.0f, 1.0f));
        player.setFlySpeed(clamp(state.flySpeed(), -1.0f, 1.0f));
        player.setFireTicks(Math.max(0, state.fireTicks()));
        player.setFallDistance(Math.max(0.0f, state.fallDistance()));

        double maximumHealth = player.getAttribute(Attribute.MAX_HEALTH) == null
                ? 20.0
                : player.getAttribute(Attribute.MAX_HEALTH).getValue();
        player.setHealth(Math.max(0.1, Math.min(state.health(), maximumHealth)));

        for (PotionEffect active : player.getActivePotionEffects()) {
            player.removePotionEffect(active.getType());
        }
        for (EffectState effect : state.effects()) {
            player.addPotionEffect(new PotionEffect(effect.type(), Math.max(0, effect.duration()),
                    Math.max(0, effect.amplifier()), effect.ambient(), effect.particles(), effect.icon()));
        }

        boolean locationRestored = false;
        if (state.location() != null) {
            World world = Bukkit.getWorld(state.location().worldId());
            if (world != null) {
                SavedLocation saved = state.location();
                Location destination = new Location(world, saved.x(), saved.y(), saved.z(),
                        saved.yaw(), saved.pitch());
                if (isValid(destination)) {
                    locationRestored = player.teleport(destination);
                }
            }
        }
        return new RestoreResult(locationRestored);
    }

    private void writeItems(DataOutputStream output, ItemStack[] items) throws IOException {
        output.writeInt(items.length);
        for (ItemStack item : items) {
            writeItem(output, item);
        }
    }

    private void writeItem(DataOutputStream output, ItemStack item) throws IOException {
        if (item == null || item.getType().isAir()) {
            output.writeInt(-1);
            return;
        }
        byte[] bytes = item.serializeAsBytes();
        if (bytes.length > MAX_ITEM_BYTES) {
            throw new IOException("Item state exceeds maximum supported size");
        }
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    private byte[][] readItems(DataInputStream input, int expectedCount) throws IOException {
        int count = input.readInt();
        if (count != expectedCount) {
            throw new IOException("Unexpected inventory size in player state: " + count
                    + " (expected " + expectedCount + ")");
        }
        byte[][] items = new byte[count][];
        for (int i = 0; i < count; i++) {
            items[i] = readItem(input);
        }
        return items;
    }

    private byte[] readItem(DataInputStream input) throws IOException {
        int length = input.readInt();
        if (length == -1) {
            return null;
        }
        if (length < 0 || length > MAX_ITEM_BYTES || length > input.available()) {
            throw new IOException("Invalid item payload length: " + length);
        }
        return input.readNBytes(length);
    }

    private ItemStack[] decodeItems(byte[][] encoded) throws IOException {
        ItemStack[] result = new ItemStack[encoded.length];
        for (int i = 0; i < encoded.length; i++) {
            result[i] = decodeItem(encoded[i]);
        }
        return result;
    }

    private ItemStack decodeItem(byte[] encoded) throws IOException {
        if (encoded == null) {
            return null;
        }
        try {
            return ItemStack.deserializeBytes(encoded);
        } catch (RuntimeException exception) {
            throw new IOException("Could not decode an item in player state", exception);
        }
    }

    private boolean isValid(Location location) {
        return Double.isFinite(location.getX()) && Double.isFinite(location.getY())
                && Double.isFinite(location.getZ()) && Float.isFinite(location.getYaw())
                && Float.isFinite(location.getPitch())
                && location.getY() >= location.getWorld().getMinHeight()
                && location.getY() < location.getWorld().getMaxHeight();
    }

    private float clamp(float value, float minimum, float maximum) {
        if (!Float.isFinite(value)) {
            return minimum;
        }
        return Math.max(minimum, Math.min(value, maximum));
    }

    private record PlayerState(
            byte[][] storage,
            byte[][] armor,
            byte[] offhand,
            int heldSlot,
            double health,
            int food,
            float saturation,
            float exhaustion,
            int totalExperience,
            int level,
            float experience,
            GameMode gameMode,
            boolean allowFlight,
            boolean flying,
            float walkSpeed,
            float flySpeed,
            int fireTicks,
            float fallDistance,
            List<EffectState> effects,
            SavedLocation location
    ) {
    }

    private record EffectState(
            PotionEffectType type,
            int duration,
            int amplifier,
            boolean ambient,
            boolean particles,
            boolean icon
    ) {
    }

    private record SavedLocation(UUID worldId, double x, double y, double z, float yaw, float pitch) {
    }

    public record RestoreResult(boolean locationRestored) {
    }
}

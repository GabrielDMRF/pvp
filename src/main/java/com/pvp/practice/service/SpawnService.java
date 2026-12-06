package com.pvp.practice.service;

import com.pvp.practice.PracticeTournamentPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

public final class SpawnService {
    private final PracticeTournamentPlugin plugin;
    private final File file;
    private YamlConfiguration data;

    public SpawnService(PracticeTournamentPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "spawn.yml");
        load();
    }

    public void setSpawn(Location location) throws IOException {
        if (location.getWorld() == null
                || !Double.isFinite(location.getX())
                || !Double.isFinite(location.getY())
                || !Double.isFinite(location.getZ())
                || !Float.isFinite(location.getYaw())
                || !Float.isFinite(location.getPitch())) {
            throw new IllegalArgumentException("Spawn location must have a loaded world and finite coordinates");
        }

        YamlConfiguration updated = new YamlConfiguration();
        updated.set("world.uuid", location.getWorld().getUID().toString());
        updated.set("world.name", location.getWorld().getName());
        updated.set("x", location.getX());
        updated.set("y", location.getY());
        updated.set("z", location.getZ());
        updated.set("yaw", location.getYaw());
        updated.set("pitch", location.getPitch());

        Path temporaryFile = Files.createTempFile(file.toPath().getParent(), "spawn-", ".yml.tmp");
        try {
            updated.save(temporaryFile.toFile());
            try {
                Files.move(temporaryFile, file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporaryFile, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            data = updated;
        } finally {
            Files.deleteIfExists(temporaryFile);
        }
    }

    public Location getSpawn() {
        if ((!data.contains("world.uuid") && !data.contains("world.name"))
                || !data.contains("x") || !data.contains("y") || !data.contains("z")) {
            return null;
        }

        World world = null;
        String worldId = data.getString("world.uuid");
        if (worldId != null) {
            try {
                world = Bukkit.getWorld(UUID.fromString(worldId));
            } catch (IllegalArgumentException exception) {
                plugin.getLogger().severe("Invalid world UUID in spawn.yml: " + worldId);
            }
        }
        if (world == null) {
            String worldName = data.getString("world.name");
            if (worldName != null) {
                world = Bukkit.getWorld(worldName);
            }
        }
        if (world == null) {
            return null;
        }

        double x = data.getDouble("x");
        double y = data.getDouble("y");
        double z = data.getDouble("z");
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || y < world.getMinHeight() || y >= world.getMaxHeight()) {
            plugin.getLogger().severe("Invalid spawn coordinates in spawn.yml for world " + world.getName());
            return null;
        }

        return new Location(world,
                x,
                y,
                z,
                (float) data.getDouble("yaw"),
                (float) data.getDouble("pitch"));
    }

    public boolean teleport(Player player, boolean notify, boolean reportUnavailable) {
        Location spawn = getSpawn();
        if (spawn == null) {
            if (reportUnavailable) {
                player.sendMessage(plugin.message(data.contains("world.uuid")
                        || data.contains("world.name")
                        ? "spawn-world-unavailable"
                        : "spawn-not-set"));
            }
            return false;
        }
        if (!player.teleport(spawn, PlayerTeleportEvent.TeleportCause.PLUGIN)) {
            plugin.getLogger().warning("Spawn teleport failed for " + player.getUniqueId()
                    + " (" + player.getName() + ")");
            player.sendMessage(plugin.message("spawn-teleport-failed"));
            return false;
        }
        if (notify) {
            player.sendMessage(plugin.message("spawn-teleported"));
        }
        return true;
    }

    private void load() {
        if (!plugin.getDataFolder().exists() && !plugin.getDataFolder().mkdirs()) {
            throw new IllegalStateException("Could not create plugin data directory: " + plugin.getDataFolder());
        }
        data = YamlConfiguration.loadConfiguration(file);
    }
}

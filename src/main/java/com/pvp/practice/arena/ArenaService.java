package com.pvp.practice.arena;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.database.DatabaseService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;

public final class ArenaService {
    private final PracticeTournamentPlugin plugin;
    private final DatabaseService database;
    private final YamlConfiguration config;
    private final ArenaSnapshotCodec snapshotCodec = new ArenaSnapshotCodec();
    private final ExecutorService compressionExecutor;
    private final Map<String, Arena> arenas = new HashMap<>();
    private final int maximumBlocks;
    private final int captureBatchSize;
    private final int resetBatchSize;
    private final long taskPeriodTicks;
    private boolean recoveryComplete;

    public ArenaService(PracticeTournamentPlugin plugin, DatabaseService database) {
        this.plugin = plugin;
        this.database = database;
        this.compressionExecutor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "PracticeTournament-ArenaSnapshots");
            thread.setDaemon(true);
            return thread;
        });
        this.config = YamlConfiguration.loadConfiguration(
                new java.io.File(plugin.getDataFolder(), "arenas.yml"));
        maximumBlocks = config.getInt("storage.maximum-blocks-per-arena", 100_000);
        captureBatchSize = config.getInt("storage.snapshot-blocks-per-tick", 500);
        resetBatchSize = config.getInt("storage.reset-blocks-per-tick", 500);
        taskPeriodTicks = config.getLong("storage.task-period-ticks", 1L);
        if (maximumBlocks < 1 || maximumBlocks > 1_000_000
                || captureBatchSize < 1 || captureBatchSize > 20_000
                || resetBatchSize < 1 || resetBatchSize > 20_000
                || taskPeriodTicks < 1 || taskPeriodTicks > 100) {
            throw new IllegalArgumentException("Invalid arena storage limits in arenas.yml");
        }
        loadDefinitions();
    }

    public CompletableFuture<Void> recover() {
        return database.loadArenaRecoveries().thenCompose(records -> {
            Map<String, DatabaseService.ArenaRecoveryRecord> recordsById = new HashMap<>();
            Map<String, LoadedRecovery> loadedById = new HashMap<>();
            for (DatabaseService.ArenaRecoveryRecord record : records) {
                recordsById.put(record.arenaId(), record);
                try {
                    loadedById.put(record.arenaId(), new LoadedRecovery(record,
                            snapshotCodec.decode(record.snapshot(), maximumBlocks), null));
                } catch (IOException | RuntimeException exception) {
                    loadedById.put(record.arenaId(), new LoadedRecovery(record, null, exception));
                }
            }

            return onMainThread(() -> {
                List<CompletableFuture<Void>> recoveries = new ArrayList<>();
                for (Arena arena : arenas.values()) {
                    LoadedRecovery loaded = loadedById.get(arena.id);
                    if (loaded == null) {
                        arena.status = ArenaStatus.DISABLED;
                        continue;
                    }
                    recordsById.remove(arena.id);
                    if (loaded.error() != null) {
                        disableAfterError(arena, "could not load recovery snapshot", loaded.error());
                        continue;
                    }
                    ArenaSnapshotCodec.Snapshot snapshot = loaded.snapshot();
                    DatabaseService.ArenaRecoveryRecord record = loaded.record();
                    ArenaStatus storedStatus;
                    try {
                        storedStatus = ArenaStatus.valueOf(record.status());
                    } catch (IllegalArgumentException | NullPointerException exception) {
                        disableAfterError(arena, "recovery record has an unknown state", exception);
                        continue;
                    }
                    if (!record.worldId().equals(arena.worldId)
                            || !snapshot.worldId().equals(arena.worldId)
                            || !snapshot.bounds().equals(arena.bounds)) {
                        disableAfterError(arena, "snapshot metadata differs from configured arena", null);
                        continue;
                    }
                    arena.snapshot = snapshot;
                    if (storedStatus == ArenaStatus.IN_USE || storedStatus == ArenaStatus.RESETTING) {
                        arena.status = ArenaStatus.RESETTING;
                        recoveries.add(resetArena(arena, null));
                    } else if (storedStatus == ArenaStatus.DISABLED || !arena.enabled) {
                        arena.status = ArenaStatus.DISABLED;
                    } else {
                        arena.status = ArenaStatus.AVAILABLE;
                    }
                }
                for (DatabaseService.ArenaRecoveryRecord orphan : recordsById.values()) {
                    plugin.getLogger().severe("Recovery snapshot exists for unconfigured arena '"
                            + orphan.arenaId() + "'; it must be restored manually before the arena is used");
                }
                return CompletableFuture.allOf(recoveries.toArray(CompletableFuture[]::new));
            });
        }).whenComplete((ignored, exception) ->
                onMain(() -> recoveryComplete = exception == null));
    }

    public void create(Player creator, String rawId) {
        String id = normalizeId(rawId);
        if (!id.matches("[a-z0-9_-]{1,32}")) {
            send(creator, "arena-invalid-id");
            return;
        }
        if (arenas.containsKey(id)) {
            send(creator, "arena-exists");
            return;
        }
        Arena arena = new Arena(id, creator.getWorld().getUID(), creator.getWorld().getName());
        arenas.put(id, arena);
        saveDefinitions();
        persistDefinition(arena).whenComplete((ignored, exception) -> {
            if (exception != null) {
                plugin.getLogger().log(Level.SEVERE, "Could not persist new arena " + id, exception);
            }
        });
        send(creator, "arena-created");
    }

    public void setCorner(Player admin, String id, boolean first) {
        Arena arena = arenas.get(normalizeId(id));
        if (arena == null) {
            send(admin, "arena-not-found");
            return;
        }
        if (!requireConfigurable(admin, arena)) {
            return;
        }
        if (!arena.worldId.equals(admin.getWorld().getUID())) {
            send(admin, "arena-wrong-world");
            return;
        }
        Location location = admin.getLocation();
        ArenaPoint point = new ArenaPoint(location.getBlockX(), location.getBlockY(), location.getBlockZ());
        if (first) {
            arena.cornerOne = point;
        } else {
            arena.cornerTwo = point;
        }
        arena.bounds = arena.cornerOne == null || arena.cornerTwo == null
                ? null
                : ArenaBounds.between(arena.cornerOne.x(), arena.cornerOne.y(), arena.cornerOne.z(),
                arena.cornerTwo.x(), arena.cornerTwo.y(), arena.cornerTwo.z());
        arena.snapshot = null;
        arena.enabled = false;
        arena.status = ArenaStatus.DISABLED;
        saveDefinitions();
        persistDefinition(arena).thenCompose(ignored -> database.deleteArenaRecovery(arena.id))
                .whenComplete((ignored, exception) -> {
                    if (exception != null) {
                        onMain(() -> disableAfterError(arena,
                                "could not invalidate old snapshot after bounds changed", exception));
                    }
                });
        send(admin, "arena-corner-set");
    }

    public void addSpawn(Player admin, String id, int team) {
        Arena arena = arenas.get(normalizeId(id));
        if (arena == null) {
            send(admin, "arena-not-found");
            return;
        }
        if (!requireConfigurable(admin, arena)) {
            return;
        }
        if (team < 1 || team > 32 || !arena.worldId.equals(admin.getWorld().getUID())) {
            send(admin, "arena-invalid-spawn");
            return;
        }
        arena.spawns.computeIfAbsent(team, ignored -> new ArrayList<>())
                .add(ArenaPosition.from(admin.getLocation()));
        saveDefinitions();
        persistDefinition(arena).whenComplete((ignored, exception) -> {
            if (exception != null) {
                plugin.getLogger().log(Level.SEVERE, "Could not persist spawn for arena " + arena.id, exception);
            }
        });
        send(admin, "arena-spawn-added");
    }

    public void clearSpawns(Player admin, String id, int team) {
        Arena arena = arenas.get(normalizeId(id));
        if (arena == null) {
            send(admin, "arena-not-found");
            return;
        }
        if (!requireConfigurable(admin, arena)) {
            return;
        }
        if (team < 1 || team > 32) {
            send(admin, "arena-invalid-spawn");
            return;
        }
        arena.spawns.remove(team);
        saveDefinitions();
        persistDefinition(arena).whenComplete((ignored, exception) -> {
            if (exception != null) {
                plugin.getLogger().log(Level.SEVERE, "Could not persist spawn removal for arena " + arena.id,
                        exception);
            }
        });
        send(admin, "arena-spawns-cleared");
    }

    public void captureSnapshot(Player admin, String id) {
        Arena arena = arenas.get(normalizeId(id));
        if (arena == null) {
            send(admin, "arena-not-found");
            return;
        }
        if (!requireConfigurable(admin, arena)) {
            return;
        }
        if (arena.bounds == null || !arena.worldId.equals(admin.getWorld().getUID())) {
            send(admin, "arena-config-incomplete");
            return;
        }
        World world = Bukkit.getWorld(arena.worldId);
        if (world == null || !allChunksLoaded(world, arena.bounds)) {
            send(admin, "arena-chunks-unloaded");
            return;
        }
        long count;
        try {
            count = arena.bounds.blockCount();
        } catch (ArithmeticException exception) {
            send(admin, "arena-region-too-large");
            return;
        }
        if (count > maximumBlocks) {
            send(admin, "arena-region-too-large");
            return;
        }

        arena.enabled = false;
        arena.snapshot = null;
        arena.status = ArenaStatus.DISABLED;
        saveDefinitions();
        arena.operation = true;
        arena.status = ArenaStatus.DISABLED;
        List<ArenaSnapshotCodec.BlockRecord> blocks = new ArrayList<>((int) count);
        int width = arena.bounds.maxX() - arena.bounds.minX() + 1;
        int height = arena.bounds.maxY() - arena.bounds.minY() + 1;
        int total = (int) count;
        final int[] index = {0};
        BukkitTask task = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            try {
                int end = Math.min(total, index[0] + captureBatchSize);
                for (; index[0] < end; index[0]++) {
                    int x = arena.bounds.minX() + index[0] % width;
                    int y = arena.bounds.minY() + (index[0] / width) % height;
                    int z = arena.bounds.minZ() + index[0] / (width * height);
                    Block block = world.getBlockAt(x, y, z);
                    blocks.add(snapshotCodec.capture(block));
                }
                if (index[0] >= total) {
                    finishCapture(arena, admin, world, blocks);
                    return;
                }
            } catch (IOException | RuntimeException exception) {
                if (arena.operationTask != null) {
                    arena.operationTask.cancel();
                    arena.operationTask = null;
                }
                arena.operation = false;
                arena.status = ArenaStatus.DISABLED;
                plugin.getLogger().log(Level.SEVERE, "Snapshot capture failed for arena " + arena.id
                        + " at block index " + index[0], exception);
                send(admin, "arena-snapshot-failed");
                return;
            }
        }, 1L, taskPeriodTicks);
        arena.operationTask = task;
        send(admin, "arena-snapshot-started");
    }

    public CompletableFuture<Optional<ArenaLease>> reserve(
            String modeId,
            String kitId,
            int playersPerTeam,
            int teamCount
    ) {
        requireMainThread();
        if (!recoveryComplete) {
            return CompletableFuture.failedFuture(new IllegalStateException("Arena recovery is not complete"));
        }
        if (playersPerTeam < 1 || teamCount < 1 || teamCount > 32) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid arena team sizes"));
        }
        for (Arena arena : arenas.values()) {
            if (arena.status != ArenaStatus.AVAILABLE || !arena.enabled || arena.operation
                    || !isAllowed(arena.modes, modeId) || !isAllowed(arena.kits, kitId)
                    || !hasSafeSpawns(arena, playersPerTeam, teamCount)) {
                continue;
            }
            UUID reservationId = UUID.randomUUID();
            arena.reservationId = reservationId;
            arena.status = ArenaStatus.RESERVED;
            ArenaLease lease = new ArenaLease(arena.id, reservationId);
            CompletableFuture<Optional<ArenaLease>> result = new CompletableFuture<>();
            database.updateArenaStatus(arena.id, ArenaStatus.RESERVED.name())
                    .whenComplete((ignored, exception) -> {
                        if (exception != null) {
                            onMain(() -> {
                                arena.status = ArenaStatus.DISABLED;
                                arena.reservationId = null;
                            });
                            result.completeExceptionally(exception);
                        } else {
                            result.complete(Optional.of(lease));
                        }
                    });
            return result;
        }
        return CompletableFuture.completedFuture(Optional.empty());
    }

    public CompletableFuture<Boolean> markInUse(ArenaLease lease) {
        requireMainThread();
        Arena arena = findLease(lease, ArenaStatus.RESERVED);
        if (arena == null) {
            return CompletableFuture.completedFuture(false);
        }
        arena.status = ArenaStatus.IN_USE;
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        database.updateArenaStatus(arena.id, ArenaStatus.IN_USE.name())
                .whenComplete((ignored, exception) -> onMain(() -> {
                    if (exception != null) {
                        disableAfterError(arena, "could not persist IN_USE state", exception);
                        result.completeExceptionally(exception);
                    } else {
                        result.complete(true);
                    }
                }));
        return result;
    }

    public CompletableFuture<Void> reset(ArenaLease lease) {
        requireMainThread();
        Arena arena = findLease(lease, ArenaStatus.IN_USE, ArenaStatus.RESERVED, ArenaStatus.RESETTING);
        if (arena == null || arena.snapshot == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Arena lease or snapshot is invalid"));
        }
        arena.status = ArenaStatus.RESETTING;
        CompletableFuture<Void> resetting = database.updateArenaStatus(arena.id, ArenaStatus.RESETTING.name())
                .thenCompose(ignored -> onMainThread(() -> resetArena(arena, lease)));
        return resetting.whenComplete((ignored, exception) -> {
            if (exception != null) {
                onMain(() -> disableAfterError(arena, "could not start reset", exception));
            }
        });
    }

    public CompletableFuture<Void> resetByAdmin(String rawId) {
        requireMainThread();
        if (!recoveryComplete) {
            return CompletableFuture.failedFuture(new IllegalStateException("Arena recovery is not complete"));
        }
        Arena arena = arenas.get(normalizeId(rawId));
        if (arena == null || arena.snapshot == null || arena.operation
                || arena.status == ArenaStatus.RESERVED || arena.status == ArenaStatus.IN_USE) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Arena is missing, busy, or has no verified snapshot"));
        }
        arena.status = ArenaStatus.RESETTING;
        return database.updateArenaStatus(arena.id, ArenaStatus.RESETTING.name())
                .thenCompose(ignored -> onMainThread(() -> resetArena(arena, null)))
                .whenComplete((ignored, exception) -> {
                    if (exception != null) {
                        onMain(() -> disableAfterError(arena, "could not start administrator reset", exception));
                    }
                });
    }

    public ArenaStatus getStatus(String id) {
        Arena arena = arenas.get(normalizeId(id));
        return arena == null ? null : arena.status;
    }

    public Optional<Location> getSpawnLocation(ArenaLease lease, int team, int playerIndex) {
        requireMainThread();
        Arena arena = findLease(lease, ArenaStatus.IN_USE);
        if (arena == null || playerIndex < 0) {
            return Optional.empty();
        }
        World world = Bukkit.getWorld(arena.worldId);
        List<ArenaPosition> positions = arena.spawns.get(team);
        if (world == null || positions == null || playerIndex >= positions.size()) {
            return Optional.empty();
        }
        return Optional.of(positions.get(playerIndex).toLocation(world));
    }

    public int getSpawnCapacity(ArenaLease lease, int team) {
        requireMainThread();
        Arena arena = findLease(lease, ArenaStatus.IN_USE);
        if (arena == null) {
            return 0;
        }
        return arena.spawns.getOrDefault(team, List.of()).size();
    }

    public boolean containsLocation(ArenaLease lease, Location location) {
        requireMainThread();
        Arena arena = findLease(lease, ArenaStatus.IN_USE);
        return arena != null && arena.bounds != null && location.getWorld() != null
                && location.getWorld().getUID().equals(arena.worldId)
                && arena.bounds.contains(location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    public Set<String> getArenaIds() {
        return Set.copyOf(arenas.keySet());
    }

    public List<ArenaAdminView> getAdminSnapshot() {
        requireMainThread();
        return arenas.values().stream()
                .map(arena -> new ArenaAdminView(
                        arena.id,
                        arena.worldName,
                        arena.status.name(),
                        arena.enabled,
                        arena.modes.stream().sorted().toList(),
                        arena.kits.stream().sorted().toList(),
                        arena.spawns.entrySet().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                                entry -> entry.getKey(), entry -> entry.getValue().size()
                        ))
                ))
                .sorted((first, second) -> first.id().compareTo(second.id()))
                .toList();
    }

    public CompletableFuture<Void> setEnabledFromApi(String rawId, boolean enabled) {
        return onMainThread(() -> {
            if (!recoveryComplete) {
                return CompletableFuture.failedFuture(
                        new IllegalStateException("Arena recovery is not complete"));
            }
            Arena arena = arenas.get(normalizeId(rawId));
            if (arena == null) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("Arena not found"));
            }
            if (arena.operation || arena.status == ArenaStatus.RESERVED
                    || arena.status == ArenaStatus.IN_USE || arena.status == ArenaStatus.RESETTING) {
                return CompletableFuture.failedFuture(new IllegalStateException("Arena is busy"));
            }
            if (enabled && (arena.snapshot == null || arena.bounds == null || !hasMinimumSpawns(arena))) {
                return CompletableFuture.failedFuture(new IllegalStateException("Arena configuration is incomplete"));
            }
            if (enabled && Bukkit.getWorld(arena.worldId) == null) {
                return CompletableFuture.failedFuture(new IllegalStateException("Arena world is unavailable"));
            }

            arena.enabled = enabled;
            arena.status = enabled ? ArenaStatus.AVAILABLE : ArenaStatus.DISABLED;
            CompletableFuture<Void> persisted;
            if (enabled) {
                persisted = database.updateArenaStatus(arena.id, ArenaStatus.AVAILABLE.name());
            } else {
                saveDefinitions();
                persisted = persistDefinition(arena);
                if (arena.snapshot != null) {
                    persisted = persisted.thenCompose(ignored ->
                            database.updateArenaStatus(arena.id, ArenaStatus.DISABLED.name()));
                }
            }
            CompletableFuture<Void> result = new CompletableFuture<>();
            persisted.whenComplete((ignored, exception) -> onMain(() -> {
                if (exception != null) {
                    disableAfterError(arena, "could not change arena state through API", exception);
                    result.completeExceptionally(exception);
                    return;
                }
                saveDefinitions();
                result.complete(null);
            }));
            return result;
        });
    }

    public CompletableFuture<Void> configureCompatibilityFromApi(
            String rawId,
            List<String> rawModes,
            List<String> rawKits
    ) {
        return onMainThread(() -> {
            Arena arena = arenas.get(normalizeId(rawId));
            if (arena == null) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("Arena not found"));
            }
            if (arena.operation || arena.status == ArenaStatus.RESERVED
                    || arena.status == ArenaStatus.IN_USE || arena.status == ArenaStatus.RESETTING) {
                return CompletableFuture.failedFuture(new IllegalStateException("Arena is busy"));
            }
            if (rawModes == null || rawKits == null) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("Modes and kits are required"));
            }
            Set<String> modes = parseCompatibility(String.join(",", rawModes), Set.of(
                    "1v1", "2v2", "3v3", "ffa", "team_ffa"));
            Set<String> kits = parseCompatibility(String.join(",", rawKits), null);
            if (modes == null || kits == null
                    || kits.stream().anyMatch(kit -> plugin.getKitService().get(kit).isEmpty())
                    || (!modes.isEmpty() && !kits.isEmpty() && kits.stream().anyMatch(kit ->
                    modes.stream().noneMatch(mode -> plugin.getKitService().isCompatible(kit, mode))))) {
                return CompletableFuture.failedFuture(new IllegalArgumentException(
                        "Arena modes and kits are invalid or incompatible"));
            }

            Set<String> previousModes = Set.copyOf(arena.modes);
            Set<String> previousKits = Set.copyOf(arena.kits);
            arena.modes.clear();
            arena.modes.addAll(modes);
            arena.kits.clear();
            arena.kits.addAll(kits);
            CompletableFuture<Void> result = new CompletableFuture<>();
            persistDefinition(arena).whenComplete((ignored, exception) -> onMain(() -> {
                if (exception != null) {
                    arena.modes.clear();
                    arena.modes.addAll(previousModes);
                    arena.kits.clear();
                    arena.kits.addAll(previousKits);
                    saveDefinitions();
                    disableAfterError(arena, "could not persist arena compatibility", exception);
                    result.completeExceptionally(exception);
                    return;
                }
                saveDefinitions();
                result.complete(null);
            }));
            return result;
        });
    }

    public boolean isProtectedFromModification(World world, int x, int y, int z) {
        for (Arena arena : arenas.values()) {
            if (arena.worldId.equals(world.getUID()) && arena.bounds != null
                    && arena.bounds.contains(x, y, z) && arena.status != ArenaStatus.IN_USE) {
                return true;
            }
        }
        return false;
    }

    private void finishCapture(
            Arena arena,
            Player admin,
            World world,
            List<ArenaSnapshotCodec.BlockRecord> blocks
    ) {
        arena.operationTask.cancel();
        arena.operationTask = null;
        ArenaSnapshotCodec.Snapshot snapshot = new ArenaSnapshotCodec.Snapshot(
                world.getUID(), arena.bounds, List.copyOf(blocks));
        arena.operation = true;
        CompletableFuture.supplyAsync(() -> {
                    try {
                        return snapshotCodec.encode(snapshot);
                    } catch (IOException exception) {
                        throw new CompletionException(exception);
                    }
                }, compressionExecutor)
                .thenCompose(bytes -> persistDefinition(arena)
                        .thenCompose(ignored -> database.saveArenaRecovery(
                                arena.id, arena.worldId, bytes, ArenaStatus.DISABLED.name()))
                        .thenApply(ignored -> bytes))
                .whenComplete((bytes, exception) -> onMain(() -> {
                    arena.operation = false;
                    if (exception != null) {
                        disableAfterError(arena, "could not persist snapshot", exception);
                        send(admin, "arena-snapshot-failed");
                        return;
                    }
                    arena.snapshot = snapshot;
                    arena.status = ArenaStatus.DISABLED;
                    send(admin, "arena-snapshot-saved");
                }));
    }

    private CompletableFuture<Void> resetArena(Arena arena, ArenaLease lease) {
        World world = Bukkit.getWorld(arena.worldId);
        if (world == null || arena.snapshot == null || !allChunksLoaded(world, arena.bounds)) {
            disableAfterError(arena, "world or snapshot is unavailable during reset", null);
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Arena world/chunks or snapshot unavailable for " + arena.id));
        }

        CompletableFuture<Void> result = new CompletableFuture<>();
        int total = arena.snapshot.blocks().size();
        int[] index = {0};
        arena.operation = true;
        arena.operationTask = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            try {
                int end = Math.min(total, index[0] + resetBatchSize);
                for (; index[0] < end; index[0]++) {
                    snapshotCodec.restoreBlock(world, arena.bounds, index[0],
                            arena.snapshot.blocks().get(index[0]));
                }
                if (index[0] >= total) {
                    arena.operationTask.cancel();
                    arena.operationTask = null;
                    ArenaStatus finalStatus = arena.enabled ? ArenaStatus.AVAILABLE : ArenaStatus.DISABLED;
                    database.updateArenaStatus(arena.id, finalStatus.name())
                            .whenComplete((ignored, exception) -> onMain(() -> {
                                arena.operation = false;
                                if (exception != null) {
                                    disableAfterError(arena, "could not persist completed reset", exception);
                                    result.completeExceptionally(exception);
                                } else {
                                    arena.status = finalStatus;
                                    arena.reservationId = null;
                                    result.complete(null);
                                }
                            }));
                }
            } catch (IOException | RuntimeException exception) {
                if (arena.operationTask != null) {
                    arena.operationTask.cancel();
                    arena.operationTask = null;
                }
                disableAfterError(arena, "reset failed at block index " + index[0], exception);
                result.completeExceptionally(exception);
            }
        }, 1L, taskPeriodTicks);
        return result;
    }

    private void enableArena(Player admin, Arena arena) {
        if (!recoveryComplete) {
            send(admin, "arena-recovery-pending");
            return;
        }
        if (arena.snapshot == null || arena.bounds == null || !hasMinimumSpawns(arena)) {
            send(admin, "arena-config-incomplete");
            return;
        }
        if (Bukkit.getWorld(arena.worldId) == null) {
            send(admin, "arena-world-unavailable");
            return;
        }
        arena.enabled = true;
        arena.status = ArenaStatus.AVAILABLE;
        database.updateArenaStatus(arena.id, ArenaStatus.AVAILABLE.name())
                .whenComplete((ignored, exception) -> onMain(() -> {
                    if (exception != null) {
                        disableAfterError(arena, "could not enable arena", exception);
                        send(admin, "arena-persist-failed");
                    } else {
                        saveDefinitions();
                        send(admin, "arena-enabled");
                    }
                }));
    }

    private void disableArena(Player admin, Arena arena) {
        if (arena.status == ArenaStatus.RESERVED || arena.status == ArenaStatus.IN_USE
                || arena.status == ArenaStatus.RESETTING || arena.operation) {
            send(admin, "arena-busy");
            return;
        }
        arena.enabled = false;
        arena.status = ArenaStatus.DISABLED;
        saveDefinitions();
        CompletableFuture<Void> persisted = persistDefinition(arena);
        if (arena.snapshot != null) {
            persisted = persisted.thenCompose(ignored ->
                    database.updateArenaStatus(arena.id, ArenaStatus.DISABLED.name()));
        }
        persisted
                .whenComplete((ignored, exception) -> onMain(() -> {
                    if (exception != null) {
                        disableAfterError(arena, "could not disable arena", exception);
                        send(admin, "arena-persist-failed");
                    } else {
                        send(admin, "arena-disabled");
                    }
                }));
    }

    private boolean hasSafeSpawns(Arena arena, int playersPerTeam, int teamCount) {
        if (!validSpawns(arena)) {
            return false;
        }
        World world = Bukkit.getWorld(arena.worldId);
        if (world == null || !allChunksLoaded(world, arena.bounds)) {
            return false;
        }
        for (int team = 1; team <= teamCount; team++) {
            List<ArenaPosition> positions = arena.spawns.get(team);
            if (positions == null || positions.size() < playersPerTeam) {
                return false;
            }
            for (int i = 0; i < playersPerTeam; i++) {
                Location location = positions.get(i).toLocation(world);
                if (!isSafeSpawn(world, arena.bounds, location)) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean validSpawns(Arena arena) {
        return arena.bounds != null && !arena.spawns.getOrDefault(1, List.of()).isEmpty();
    }

    private boolean hasMinimumSpawns(Arena arena) {
        if (arena.modes.isEmpty()) {
            return hasSafeSpawns(arena, 1, 2);
        }
        for (String mode : arena.modes) {
            int teams = mode.equals("ffa") ? 1 : 2;
            if (!hasSafeSpawns(arena, 1, teams)) {
                return false;
            }
        }
        return true;
    }

    private boolean isSafeSpawn(World world, ArenaBounds bounds, Location location) {
        if (location.getWorld() == null || !location.getWorld().getUID().equals(world.getUID())
                || !bounds.contains(location.getBlockX(), location.getBlockY(), location.getBlockZ())
                || location.getY() < world.getMinHeight() + 1 || location.getY() >= world.getMaxHeight() - 1) {
            return false;
        }
        Block feet = world.getBlockAt(location);
        return feet.isPassable()
                && world.getBlockAt(location.getBlockX(), location.getBlockY() + 1, location.getBlockZ()).isPassable()
                && world.getBlockAt(location.getBlockX(), location.getBlockY() - 1, location.getBlockZ()).getType()
                .isSolid();
    }

    private boolean allChunksLoaded(World world, ArenaBounds bounds) {
        int minChunkX = bounds.minX() >> 4;
        int maxChunkX = bounds.maxX() >> 4;
        int minChunkZ = bounds.minZ() >> 4;
        int maxChunkZ = bounds.maxZ() >> 4;
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                if (!world.isChunkLoaded(chunkX, chunkZ)) {
                    return false;
                }
            }
        }
        return true;
    }

    private Arena findLease(ArenaLease lease, ArenaStatus... allowed) {
        if (lease == null) {
            return null;
        }
        Arena arena = arenas.get(lease.arenaId());
        if (arena == null || !lease.reservationId().equals(arena.reservationId)) {
            return null;
        }
        for (ArenaStatus status : allowed) {
            if (arena.status == status) {
                return arena;
            }
        }
        return null;
    }

    private boolean isAllowed(Set<String> allowed, String id) {
        return allowed.isEmpty() || allowed.contains(normalizeId(id));
    }

    private void disableAfterError(Arena arena, String operation, Throwable exception) {
        arena.operation = false;
        arena.status = ArenaStatus.DISABLED;
        arena.reservationId = null;
        if (exception == null) {
            plugin.getLogger().severe("Arena " + arena.id + " disabled: " + operation);
        } else {
            plugin.getLogger().log(Level.SEVERE, "Arena " + arena.id + " disabled: " + operation, exception);
        }
        database.updateArenaStatus(arena.id, ArenaStatus.DISABLED.name())
                .whenComplete((ignored, persistException) -> {
                    if (persistException != null) {
                        plugin.getLogger().log(Level.SEVERE,
                                "Could not persist disabled state for arena " + arena.id, persistException);
                    }
                });
    }

    private CompletableFuture<Void> persistDefinition(Arena arena) {
        return database.saveArenaDefinition(arena.id, arena.worldId,
                serializeDefinition(arena), arena.status.name());
    }

    private byte[] serializeDefinition(Arena arena) {
        StringBuilder builder = new StringBuilder();
        builder.append(arena.worldId).append('\n').append(arena.worldName).append('\n');
        builder.append("modes=").append(String.join(",", arena.modes)).append('\n');
        builder.append("kits=").append(String.join(",", arena.kits)).append('\n');
        if (arena.bounds == null) {
            builder.append("bounds=unset\n");
        } else {
            builder.append(arena.bounds.minX()).append(',').append(arena.bounds.minY()).append(',')
                    .append(arena.bounds.minZ()).append(',').append(arena.bounds.maxX()).append(',')
                    .append(arena.bounds.maxY()).append(',').append(arena.bounds.maxZ()).append('\n');
        }
        arena.spawns.forEach((team, positions) -> {
            builder.append("team=").append(team).append('\n');
            for (ArenaPosition position : positions) {
                builder.append(position.x()).append(',').append(position.y()).append(',').append(position.z())
                        .append(',').append(position.yaw()).append(',').append(position.pitch()).append('\n');
            }
        });
        return builder.toString().getBytes(StandardCharsets.UTF_8);
    }

    private void loadDefinitions() {
        ConfigurationSection section = config.getConfigurationSection("arenas");
        if (section == null) {
            throw new IllegalArgumentException("arenas.yml is missing the arenas section");
        }
        for (String rawId : section.getKeys(false)) {
            String id = normalizeId(rawId);
            try {
                ConfigurationSection arenaSection = section.getConfigurationSection(rawId);
                if (arenaSection == null || !id.matches("[a-z0-9_-]{1,32}")) {
                    throw new IllegalArgumentException("invalid arena entry");
                }
                UUID worldId = UUID.fromString(arenaSection.getString("world.uuid", ""));
                String worldName = arenaSection.getString("world.name", "");
                Arena arena = new Arena(id, worldId, worldName);
                arena.enabled = arenaSection.getBoolean("enabled", false);
                ConfigurationSection first = arenaSection.getConfigurationSection("pos1");
                ConfigurationSection second = arenaSection.getConfigurationSection("pos2");
                if (first != null && second != null) {
                    arena.cornerOne = new ArenaPoint(first.getInt("x"), first.getInt("y"), first.getInt("z"));
                    arena.cornerTwo = new ArenaPoint(second.getInt("x"), second.getInt("y"), second.getInt("z"));
                    arena.bounds = ArenaBounds.between(arena.cornerOne.x(), arena.cornerOne.y(), arena.cornerOne.z(),
                            arena.cornerTwo.x(), arena.cornerTwo.y(), arena.cornerTwo.z());
                }
                ConfigurationSection spawns = arenaSection.getConfigurationSection("spawns");
                if (spawns != null) {
                    for (String teamKey : spawns.getKeys(false)) {
                        int team = Integer.parseInt(teamKey);
                        List<ArenaPosition> positions = new ArrayList<>();
                        for (Map<?, ?> rawPosition : spawns.getMapList(teamKey)) {
                            positions.add(new ArenaPosition(worldId,
                                    number(rawPosition.get("x")), number(rawPosition.get("y")),
                                    number(rawPosition.get("z")), (float) number(rawPosition.get("yaw")),
                                    (float) number(rawPosition.get("pitch"))));
                        }
                        arena.spawns.put(team, positions);
                    }
                }
                arena.modes.addAll(normalizeIds(arenaSection.getStringList("modes")));
                arena.kits.addAll(normalizeIds(arenaSection.getStringList("kits")));
                arenas.put(id, arena);
            } catch (RuntimeException exception) {
                plugin.getLogger().log(Level.SEVERE, "Invalid arena configuration at arenas." + rawId, exception);
            }
        }
    }

    private void saveDefinitions() {
        config.set("arenas", null);
        for (Arena arena : arenas.values()) {
            String base = "arenas." + arena.id;
            config.set(base + ".world.uuid", arena.worldId.toString());
            config.set(base + ".world.name", arena.worldName);
            config.set(base + ".enabled", arena.enabled);
            if (arena.cornerOne != null) {
                config.set(base + ".pos1", Map.of(
                        "x", arena.cornerOne.x(), "y", arena.cornerOne.y(), "z", arena.cornerOne.z()));
            }
            if (arena.cornerTwo != null) {
                config.set(base + ".pos2", Map.of(
                        "x", arena.cornerTwo.x(), "y", arena.cornerTwo.y(), "z", arena.cornerTwo.z()));
            }
            for (Map.Entry<Integer, List<ArenaPosition>> entry : arena.spawns.entrySet()) {
                List<Map<String, Object>> positions = entry.getValue().stream()
                        .map(position -> position.toMap())
                        .toList();
                config.set(base + ".spawns." + entry.getKey(), positions);
            }
            config.set(base + ".modes", List.copyOf(arena.modes));
            config.set(base + ".kits", List.copyOf(arena.kits));
        }
        try {
            config.save(new java.io.File(plugin.getDataFolder(), "arenas.yml"));
        } catch (IOException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not save arenas.yml", exception);
        }
    }

    public void list(Player admin) {
        if (arenas.isEmpty()) {
            send(admin, "arena-none");
            return;
        }
        String details = arenas.values().stream()
                .map(arena -> arena.id + ": " + arena.status.name())
                .reduce((first, second) -> first + ", " + second)
                .orElse("");
        admin.sendMessage(Component.text("[Arena] ", NamedTextColor.AQUA)
                .append(Component.text(details, NamedTextColor.GRAY)));
    }

    public void showStatus(Player admin, String id) {
        Arena arena = arenas.get(normalizeId(id));
        if (arena == null) {
            send(admin, "arena-not-found");
            return;
        }
        admin.sendMessage(Component.text("[Arena] ", NamedTextColor.AQUA)
                .append(Component.text(arena.id + ": " + arena.status.name(), NamedTextColor.GRAY)));
    }

    public void close() {
        for (Arena arena : arenas.values()) {
            if (arena.operationTask != null) {
                arena.operationTask.cancel();
                arena.operationTask = null;
            }
        }
        compressionExecutor.shutdown();
    }

    private Set<String> normalizeIds(List<String> ids) {
        Set<String> result = new HashSet<>();
        for (String id : ids) {
            result.add(normalizeId(id));
        }
        return result;
    }

    private double number(Object value) {
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) {
            throw new IllegalArgumentException("Arena spawn coordinate must be numeric");
        }
        return number.doubleValue();
    }

    private boolean requireConfigurable(Player admin, Arena arena) {
        if (arena.operation || arena.status == ArenaStatus.RESERVED || arena.status == ArenaStatus.IN_USE
                || arena.status == ArenaStatus.RESETTING) {
            send(admin, "arena-busy");
            return false;
        }
        return true;
    }

    private void requireMainThread() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Arena state transitions must start on the server thread");
        }
    }

    private <T> CompletableFuture<T> onMainThread(java.util.function.Supplier<CompletableFuture<T>> action) {
        CompletableFuture<T> result = new CompletableFuture<>();
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    action.get().whenComplete((value, exception) -> {
                        if (exception == null) result.complete(value);
                        else result.completeExceptionally(exception);
                    });
                } catch (RuntimeException exception) {
                    result.completeExceptionally(exception);
                }
            });
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not schedule arena operation on server thread", exception);
            result.completeExceptionally(exception);
        }
        return result;
    }

    private void onMain(Runnable task) {
        try {
            plugin.getServer().getScheduler().runTask(plugin, task);
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not schedule arena operation on server thread", exception);
        }
    }

    private void send(Player player, String key) {
        player.sendMessage(plugin.message(key));
    }

    private String normalizeId(String id) {
        return id.trim().toLowerCase(Locale.ROOT);
    }

    public void configureCompatibility(Player admin, String id, String rawModes, String rawKits) {
        requireMainThread();
        Arena arena = arenas.get(normalizeId(id));
        if (arena == null) {
            send(admin, "arena-not-found");
            return;
        }
        if (!requireConfigurable(admin, arena)) {
            return;
        }
        Set<String> modes = parseCompatibility(rawModes, Set.of(
                "1v1", "2v2", "3v3", "ffa", "team_ffa"));
        Set<String> kits = parseCompatibility(rawKits, null);
        if (modes == null || kits == null
                || kits.stream().anyMatch(kit -> plugin.getKitService().get(kit).isEmpty())
                || (!modes.isEmpty() && !kits.isEmpty() && kits.stream().anyMatch(kit ->
                modes.stream().noneMatch(mode -> plugin.getKitService().isCompatible(kit, mode))))) {
            send(admin, "arena-invalid-compatibility");
            return;
        }

        Set<String> previousModes = Set.copyOf(arena.modes);
        Set<String> previousKits = Set.copyOf(arena.kits);
        arena.modes.clear();
        arena.modes.addAll(modes);
        arena.kits.clear();
        arena.kits.addAll(kits);
        persistDefinition(arena).whenComplete((ignored, exception) -> onMain(() -> {
            if (exception != null) {
                arena.modes.clear();
                arena.modes.addAll(previousModes);
                arena.kits.clear();
                arena.kits.addAll(previousKits);
                saveDefinitions();
                disableAfterError(arena, "could not persist arena compatibility", exception);
                send(admin, "arena-persist-failed");
                return;
            }
            saveDefinitions();
            send(admin, "arena-compatibility-updated");
        }));
    }

    private Set<String> parseCompatibility(String raw, Set<String> allowedValues) {
        if (raw.equals("*") || raw.equalsIgnoreCase("todos")) {
            return Set.of();
        }
        Set<String> values = new HashSet<>();
        for (String entry : raw.split(",", -1)) {
            String value = normalizeId(entry);
            if (value.isBlank() || !value.matches("[a-z0-9_-]+")
                    || (allowedValues != null && !allowedValues.contains(value))) {
                return null;
            }
            values.add(value);
        }
        return values;
    }

    private static final class Arena {
        private final String id;
        private final UUID worldId;
        private final String worldName;
        private final Map<Integer, List<ArenaPosition>> spawns = new HashMap<>();
        private final Set<String> modes = new HashSet<>();
        private final Set<String> kits = new HashSet<>();
        private ArenaPoint cornerOne;
        private ArenaPoint cornerTwo;
        private ArenaBounds bounds;
        private ArenaStatus status = ArenaStatus.DISABLED;
        private ArenaSnapshotCodec.Snapshot snapshot;
        private UUID reservationId;
        private boolean enabled;
        private boolean operation;
        private BukkitTask operationTask;

        private Arena(String id, UUID worldId, String worldName) {
            this.id = id;
            this.worldId = worldId;
            this.worldName = worldName;
        }
    }

    private record ArenaPoint(int x, int y, int z) {
    }

    private record LoadedRecovery(
            DatabaseService.ArenaRecoveryRecord record,
            ArenaSnapshotCodec.Snapshot snapshot,
            Throwable error
    ) {
    }

    private record ArenaPosition(UUID worldId, double x, double y, double z, float yaw, float pitch) {
        private static ArenaPosition from(Location location) {
            return new ArenaPosition(location.getWorld().getUID(), location.getX(), location.getY(),
                    location.getZ(), location.getYaw(), location.getPitch());
        }

        private Location toLocation(World world) {
            return new Location(world, x, y, z, yaw, pitch);
        }

        private Map<String, Object> toMap() {
            return Map.of("x", x, "y", y, "z", z, "yaw", yaw, "pitch", pitch);
        }
    }

    public record ArenaLease(String arenaId, UUID reservationId) {
    }

    public record ArenaAdminView(
            String id,
            String world,
            String status,
            boolean enabled,
            List<String> modes,
            List<String> kits,
            Map<Integer, Integer> spawnCounts
    ) {
        public ArenaAdminView {
            modes = List.copyOf(modes);
            kits = List.copyOf(kits);
            spawnCounts = Map.copyOf(spawnCounts);
        }
    }

    public void enable(Player admin, String id) {
        Arena arena = arenas.get(normalizeId(id));
        if (arena == null) {
            send(admin, "arena-not-found");
            return;
        }
        if (!requireConfigurable(admin, arena)) {
            return;
        }
        enableArena(admin, arena);
    }

    public void disable(Player admin, String id) {
        Arena arena = arenas.get(normalizeId(id));
        if (arena == null) {
            send(admin, "arena-not-found");
            return;
        }
        disableArena(admin, arena);
    }
}

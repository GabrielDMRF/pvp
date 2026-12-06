package com.pvp.practice.playerstate;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.database.DatabaseService;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

public final class PlayerStateManager {
    private final PracticeTournamentPlugin plugin;
    private final DatabaseService database;
    private final PlayerStateCodec codec = new PlayerStateCodec();
    private final Set<UUID> activeSessions = ConcurrentHashMap.newKeySet();
    private final Set<UUID> restoring = ConcurrentHashMap.newKeySet();

    public PlayerStateManager(PracticeTournamentPlugin plugin, DatabaseService database) {
        this.plugin = plugin;
        this.database = database;
    }

    public CompletableFuture<Void> beginSession(Player player) {
        if (!Bukkit.isPrimaryThread()) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Player state must be captured on the server thread"));
        }
        UUID playerId = player.getUniqueId();
        if (restoring.contains(playerId) || !activeSessions.add(playerId)) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Player already has an active or restoring state: " + playerId));
        }

        final byte[] snapshot;
        try {
            snapshot = codec.capture(player);
        } catch (IOException | RuntimeException exception) {
            activeSessions.remove(playerId);
            return CompletableFuture.failedFuture(exception);
        }

        return database.storePlayerState(playerId, snapshot)
                .thenAccept(stored -> {
                    if (!stored) {
                        throw new IllegalStateException(
                                "A recovery state already exists for player " + playerId);
                    }
                })
                .whenComplete((ignored, exception) -> {
                    if (exception != null) {
                        activeSessions.remove(playerId);
                        plugin.getLogger().log(Level.SEVERE,
                                "Could not persist pre-session state for player " + playerId, exception);
                    }
                });
    }

    public CompletableFuture<Boolean> restoreIfPresent(Player player) {
        UUID playerId = player.getUniqueId();
        if (!restoring.add(playerId)) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Player state restoration is already running: " + playerId));
        }

        CompletableFuture<Boolean> result = database.loadPlayerState(playerId)
                .thenCompose(saved -> {
                    if (saved.isEmpty()) {
                        return CompletableFuture.completedFuture(false);
                    }
                    return restoreOnServerThread(player, saved.get());
                });
        return result.whenComplete((restored, exception) -> {
            restoring.remove(playerId);
            if (exception == null && Boolean.TRUE.equals(restored)) {
                activeSessions.remove(playerId);
            } else if (exception != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "Could not restore saved state for player " + playerId, exception);
            }
        });
    }

    public void markDisconnected(UUID playerId) {
        activeSessions.remove(playerId);
    }

    public boolean isInSession(UUID playerId) {
        return activeSessions.contains(playerId);
    }

    private CompletableFuture<Boolean> restoreOnServerThread(Player player, byte[] payload) {
        CompletableFuture<Boolean> applied = new CompletableFuture<>();
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!player.isOnline()) {
                    applied.complete(false);
                    return;
                }
                try {
                    PlayerStateCodec.RestoreResult restoreResult = codec.restore(player, payload);
                    if (!restoreResult.locationRestored()) {
                        plugin.getLogger().warning("Player state restored without its original location for "
                                + player.getUniqueId() + "; the saved world may be unavailable");
                    }
                    database.deletePlayerState(player.getUniqueId())
                            .whenComplete((ignored, exception) -> {
                                if (exception != null) {
                                    applied.completeExceptionally(exception);
                                } else {
                                    applied.complete(true);
                                }
                            });
                } catch (IOException | RuntimeException exception) {
                    applied.completeExceptionally(exception);
                }
            });
        } catch (RuntimeException exception) {
            applied.completeExceptionally(exception);
        }
        return applied;
    }
}

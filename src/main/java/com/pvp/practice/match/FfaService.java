package com.pvp.practice.match;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.arena.ArenaService;
import com.pvp.practice.kit.KitService;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.logging.Level;

public final class FfaService {
    private final PracticeTournamentPlugin plugin;
    private final ArenaService arenaService;
    private final KitService kitService;
    private final DuelService duelService;
    private final int maximumPlayers;
    private final Map<String, FfaSession> sessionsByKit = new HashMap<>();
    private final Map<UUID, Participant> participants = new HashMap<>();
    private final Map<UUID, FfaSession> joining = new HashMap<>();
    private final Set<UUID> pendingPlayers = new HashSet<>();
    private final Set<UUID> recoveryBlockedPlayers = new HashSet<>();
    private final Map<String, UUID> startingByKit = new HashMap<>();

    public FfaService(
            PracticeTournamentPlugin plugin,
            ArenaService arenaService,
            KitService kitService,
            DuelService duelService
    ) {
        this.plugin = plugin;
        this.arenaService = arenaService;
        this.kitService = kitService;
        this.duelService = duelService;
        maximumPlayers = Math.min(64, Math.max(2, plugin.getConfig().getInt("ffa.maximum-players", 16)));
    }

    public void join(Player player, String rawKitId) {
        String kitId = rawKitId.trim().toLowerCase(java.util.Locale.ROOT);
        UUID playerId = player.getUniqueId();
        if (isInFfa(playerId) || duelService.isBusy(playerId)) {
            send(player, "ffa-already-busy");
            return;
        }
        if (!kitService.isCompatible(kitId, "ffa")) {
            send(player, "ffa-invalid-kit");
            return;
        }

        FfaSession session = sessionsByKit.get(kitId);
        if (session != null) {
            reservePlayerSlot(session, player);
            return;
        }
        if (startingByKit.containsKey(kitId)) {
            send(player, "ffa-session-starting");
            return;
        }

        pendingPlayers.add(playerId);
        startingByKit.put(kitId, playerId);
        arenaService.reserve("ffa", kitId, 1, 1)
                .whenComplete((lease, exception) -> onMain(() ->
                        handleReservation(player, kitId, lease, exception)));
    }

    public void leave(Player player) {
        Participant participant = participants.get(player.getUniqueId());
        if (participant == null || participant.leaving) {
            send(player, "ffa-not-in-session");
            return;
        }
        participant.leaving = true;
        kitService.leaveSession(player).whenComplete((restored, exception) -> onMain(() -> {
            if (exception != null || !Boolean.TRUE.equals(restored)) {
                if (player.isOnline()) {
                    participant.leaving = false;
                    if (exception != null) {
                        plugin.getLogger().log(Level.SEVERE, "Could not restore FFA state for "
                                + player.getUniqueId(), exception);
                    }
                    send(player, "ffa-leave-failed");
                    return;
                }
            }
            removeParticipant(player.getUniqueId(), participant);
            if (player.isOnline()) {
                send(player, "ffa-left");
            }
        }));
    }

    public boolean isInFfa(UUID playerId) {
        return pendingPlayers.contains(playerId) || recoveryBlockedPlayers.contains(playerId)
                || participants.containsKey(playerId);
    }

    public boolean isActiveParticipant(UUID playerId) {
        Participant participant = participants.get(playerId);
        return participant != null && !participant.leaving;
    }

    public boolean canDamage(UUID attackerId, UUID victimId) {
        if (recoveryBlockedPlayers.contains(attackerId) || recoveryBlockedPlayers.contains(victimId)) {
            return false;
        }
        Participant attacker = participants.get(attackerId);
        Participant victim = participants.get(victimId);
        return attacker != null && victim != null && !attacker.leaving && !victim.leaving
                && attacker.session == victim.session;
    }

    public boolean isMovementAllowed(UUID playerId, Location destination) {
        if (recoveryBlockedPlayers.contains(playerId)) {
            return false;
        }
        Participant participant = participants.get(playerId);
        return participant == null || participant.leaving
                || arenaService.containsLocation(participant.session.lease, destination);
    }

    public void handleDeath(Player victim) {
        Participant victimParticipant = participants.get(victim.getUniqueId());
        if (victimParticipant == null || victimParticipant.leaving) {
            return;
        }
        Player killer = victim.getKiller();
        Participant killerParticipant = killer == null ? null : participants.get(killer.getUniqueId());
        boolean credited = killer != null && !killer.getUniqueId().equals(victim.getUniqueId())
                && killerParticipant != null && !killerParticipant.leaving
                && killerParticipant.session == victimParticipant.session;
        UUID killerId = null;
        String killerName = null;
        if (credited && killer != null) {
            killerId = killer.getUniqueId();
            killerName = killer.getName();
        }
        plugin.getDatabaseService().recordFfaElimination(
                        killerId,
                        killerName,
                        victim.getUniqueId(),
                        victim.getName(),
                        victimParticipant.session.kitId)
                .whenComplete((ignored, exception) -> {
                    if (exception != null) {
                        plugin.getLogger().log(Level.SEVERE,
                                "Could not record FFA elimination for " + victim.getUniqueId(), exception);
                    }
                });
        if (credited) {
            send(killer, "ffa-kill");
        }
        send(victim, "ffa-death");
    }

    public void handleRespawn(Player player, org.bukkit.event.player.PlayerRespawnEvent event) {
        Participant participant = participants.get(player.getUniqueId());
        if (participant == null || participant.leaving) {
            return;
        }
        Location spawn = arenaService.getSpawnLocation(
                participant.session.lease, 1, participant.spawnIndex).orElse(null);
        if (spawn == null) {
            plugin.getLogger().severe("FFA spawn disappeared for player " + player.getUniqueId());
            leave(player);
            return;
        }
        event.setRespawnLocation(spawn);
        Bukkit.getScheduler().runTask(plugin, () -> {
            Participant current = participants.get(player.getUniqueId());
            if (player.isOnline() && current == participant && !participant.leaving
                    && !kitService.apply(player, participant.session.kitId, "ffa")) {
                plugin.getLogger().severe("Could not reapply FFA kit '" + participant.session.kitId
                        + "' to " + player.getUniqueId());
                leave(player);
            }
        });
    }

    public void handleQuit(Player player) {
        UUID playerId = player.getUniqueId();
        pendingPlayers.remove(playerId);
        recoveryBlockedPlayers.remove(playerId);
        FfaSession pendingSession = joining.remove(playerId);
        if (pendingSession != null) {
            releaseReservedSlot(pendingSession, playerId);
            closeIfEmpty(pendingSession);
        }
        Participant participant = participants.get(playerId);
        if (participant != null) {
            removeParticipant(playerId, participant);
        }
    }

    public void close() {
        sessionsByKit.clear();
        participants.clear();
        joining.clear();
        pendingPlayers.clear();
        recoveryBlockedPlayers.clear();
        startingByKit.clear();
    }

    private void handleReservation(
            Player player,
            String kitId,
            java.util.Optional<ArenaService.ArenaLease> lease,
            Throwable exception
    ) {
        UUID playerId = player.getUniqueId();
        if (exception != null) {
            clearStarting(kitId, playerId);
            plugin.getLogger().log(Level.SEVERE, "Could not reserve an arena for FFA kit " + kitId, exception);
            notifyIfOnline(player, "ffa-start-failed");
            return;
        }
        if (lease.isEmpty()) {
            clearStarting(kitId, playerId);
            notifyIfOnline(player, "ffa-no-arena");
            return;
        }
        if (!pendingPlayers.contains(playerId) || !player.isOnline()
                || !playerId.equals(startingByKit.get(kitId))) {
            clearStarting(kitId, playerId);
            resetUnusedReservation(lease.get());
            return;
        }

        arenaService.markInUse(lease.get()).whenComplete((marked, markException) -> onMain(() -> {
            if (markException != null || !Boolean.TRUE.equals(marked)) {
                clearStarting(kitId, playerId);
                if (markException != null) {
                    plugin.getLogger().log(Level.SEVERE, "Could not activate FFA arena", markException);
                }
                notifyIfOnline(player, "ffa-start-failed");
                return;
            }
            if (!pendingPlayers.contains(playerId) || !player.isOnline()
                    || !playerId.equals(startingByKit.get(kitId))) {
                clearStarting(kitId, playerId);
                resetUnusedReservation(lease.get());
                return;
            }
            int capacity = Math.min(maximumPlayers, arenaService.getSpawnCapacity(lease.get(), 1));
            if (capacity < 1) {
                clearStarting(kitId, playerId);
                resetUnusedReservation(lease.get());
                notifyIfOnline(player, "ffa-no-spawns");
                return;
            }

            FfaSession session = new FfaSession(kitId, lease.get(), capacity);
            sessionsByKit.put(kitId, session);
            clearStarting(kitId, playerId);
            reservePlayerSlot(session, player);
        }));
    }

    private void reservePlayerSlot(FfaSession session, Player player) {
        UUID playerId = player.getUniqueId();
        if (session.closed || sessionsByKit.get(session.kitId) != session) {
            send(player, "ffa-start-failed");
            return;
        }
        Integer spawnIndex = session.freeSlots.pollFirst();
        if (spawnIndex == null) {
            send(player, "ffa-full");
            return;
        }
        session.reservedSlots.put(playerId, spawnIndex);
        joining.put(playerId, session);
        pendingPlayers.add(playerId);
        kitService.enterSession(player, session.kitId, "ffa")
                .whenComplete((entered, exception) -> onMain(() ->
                        finishJoin(session, player, spawnIndex, Boolean.TRUE.equals(entered), exception)));
    }

    private void finishJoin(
            FfaSession session,
            Player player,
            int spawnIndex,
            boolean entered,
            Throwable exception
    ) {
        UUID playerId = player.getUniqueId();
        boolean wasPending = pendingPlayers.remove(playerId);
        joining.remove(playerId, session);
        Integer reservedIndex = session.reservedSlots.remove(playerId);
        if (exception != null) {
            plugin.getLogger().log(Level.SEVERE, "Could not enter FFA for " + playerId, exception);
        }
        if (!entered || !wasPending || !player.isOnline()
                || session.closed || sessionsByKit.get(session.kitId) != session) {
            if (reservedIndex != null) {
                session.freeSlots.add(reservedIndex);
            }
            cleanupFailedJoin(session, player, entered);
            return;
        }

        Location spawn = arenaService.getSpawnLocation(session.lease, 1, spawnIndex).orElse(null);
        Participant participant = new Participant(session, spawnIndex);
        participants.put(playerId, participant);
        session.playerIds.add(playerId);
        if (spawn == null || !player.teleport(spawn)) {
            participants.remove(playerId, participant);
            session.playerIds.remove(playerId);
            session.freeSlots.add(spawnIndex);
            cleanupFailedJoin(session, player, true);
            return;
        }
        send(player, "ffa-joined");
    }

    private void cleanupFailedJoin(FfaSession session, Player player, boolean entered) {
        if (!player.isOnline()) {
            closeIfEmpty(session);
            return;
        }
        UUID playerId = player.getUniqueId();
        recoveryBlockedPlayers.add(playerId);
        kitService.leaveSession(player).whenComplete((restored, exception) -> onMain(() -> {
            if (exception != null) {
                plugin.getLogger().log(Level.SEVERE, "Could not restore player after failed FFA entry: "
                        + playerId, exception);
                session.closed = true;
                session.recoveryFailed = true;
                sessionsByKit.remove(session.kitId, session);
                if (player.isOnline()) {
                    send(player, "ffa-recovery-required");
                }
                return;
            }
            recoveryBlockedPlayers.remove(playerId);
            send(player, entered && Boolean.TRUE.equals(restored)
                    ? "ffa-entry-rolled-back" : "ffa-start-failed");
            closeIfEmpty(session);
        }));
    }

    private void releaseReservedSlot(FfaSession session, UUID playerId) {
        Integer spawnIndex = session.reservedSlots.remove(playerId);
        if (spawnIndex != null) {
            session.freeSlots.add(spawnIndex);
        }
    }

    private void removeParticipant(UUID playerId, Participant participant) {
        if (!participants.remove(playerId, participant)) {
            return;
        }
        participant.session.playerIds.remove(playerId);
        participant.session.freeSlots.add(participant.spawnIndex);
        closeIfEmpty(participant.session);
    }

    private void closeIfEmpty(FfaSession session) {
        if (session.closed || session.recoveryFailed
                || !session.playerIds.isEmpty() || !session.reservedSlots.isEmpty()) {
            return;
        }
        session.closed = true;
        sessionsByKit.remove(session.kitId, session);
        arenaService.reset(session.lease).whenComplete((ignored, exception) -> {
            if (exception != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "Could not reset FFA arena " + session.lease.arenaId(), exception);
            }
        });
    }

    private void resetUnusedReservation(ArenaService.ArenaLease lease) {
        arenaService.reset(lease).whenComplete((ignored, exception) -> {
            if (exception != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "Could not release unused FFA arena " + lease.arenaId(), exception);
            }
        });
    }

    private void clearStarting(String kitId, UUID playerId) {
        startingByKit.remove(kitId, playerId);
        pendingPlayers.remove(playerId);
    }

    private void notifyIfOnline(Player player, String key) {
        if (player.isOnline()) {
            send(player, key);
        }
    }

    private void send(Player player, String key) {
        player.sendMessage(plugin.message(key));
    }

    private void onMain(Runnable operation) {
        try {
            Bukkit.getScheduler().runTask(plugin, operation);
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not schedule FFA operation on server thread", exception);
        }
    }

    private static final class FfaSession {
        private final String kitId;
        private final ArenaService.ArenaLease lease;
        private final Set<UUID> playerIds = new HashSet<>();
        private final Map<UUID, Integer> reservedSlots = new HashMap<>();
        private final TreeSet<Integer> freeSlots = new TreeSet<>();
        private boolean closed;
        private boolean recoveryFailed;

        private FfaSession(String kitId, ArenaService.ArenaLease lease, int capacity) {
            this.kitId = kitId;
            this.lease = lease;
            for (int index = 0; index < capacity; index++) {
                freeSlots.add(index);
            }
        }
    }

    private static final class Participant {
        private final FfaSession session;
        private final int spawnIndex;
        private boolean leaving;

        private Participant(FfaSession session, int spawnIndex) {
            this.session = session;
            this.spawnIndex = spawnIndex;
        }
    }
}

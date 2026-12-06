package com.pvp.practice.match;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.arena.ArenaService;
import com.pvp.practice.party.PartyService;
import com.pvp.practice.kit.KitService;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

public final class TeamFfaService {
    private final PracticeTournamentPlugin plugin;
    private final ArenaService arenaService;
    private final KitService kitService;
    private final PartyService partyService;
    private final DuelService duelService;
    private final int maximumPlayers;
    private final Map<String, TeamFfaSession> sessionsByKit = new HashMap<>();
    private final Map<UUID, Participant> participants = new HashMap<>();
    private final Map<UUID, JoinRequest> joiningByPlayer = new HashMap<>();
    private final Set<UUID> pendingPlayers = new HashSet<>();
    private final Set<UUID> recoveryBlockedPlayers = new HashSet<>();
    private final Map<UUID, TeamFfaSession> recoverySessionByPlayer = new HashMap<>();
    private final Map<String, JoinRequest> startingByKit = new HashMap<>();

    public TeamFfaService(
            PracticeTournamentPlugin plugin,
            ArenaService arenaService,
            KitService kitService,
            PartyService partyService,
            DuelService duelService
    ) {
        this.plugin = plugin;
        this.arenaService = arenaService;
        this.kitService = kitService;
        this.partyService = partyService;
        this.duelService = duelService;
        maximumPlayers = Math.min(64, Math.max(2, plugin.getConfig().getInt("ffa.maximum-players", 16)));
    }

    public void join(Player leader, String rawKitId) {
        UUID leaderId = leader.getUniqueId();
        PartyService.PartyView party = partyService.getParty(leaderId);
        if (party == null) {
            send(leader, "team-ffa-not-in-party");
            return;
        }
        if (!party.leaderId().equals(leaderId)) {
            send(leader, "team-ffa-leader-only");
            return;
        }
        if (party.members().size() < 2) {
            send(leader, "team-ffa-min-size");
            return;
        }
        String kitId = rawKitId.trim().toLowerCase(java.util.Locale.ROOT);
        if (!kitService.isCompatible(kitId, "team_ffa")) {
            send(leader, "team-ffa-invalid-kit");
            return;
        }
        if (!allOnline(party.members())) {
            sendTeam(party.members(), "team-ffa-player-unavailable");
            return;
        }
        if (party.members().stream().anyMatch(duelService::isBusy)) {
            sendTeam(party.members(), "ffa-already-busy");
            return;
        }
        if (startingByKit.containsKey(kitId)) {
            sendTeam(party.members(), "team-ffa-session-starting");
            return;
        }

        JoinRequest request = new JoinRequest(party, kitId);
        lockRequest(request);
        TeamFfaSession session = sessionsByKit.get(kitId);
        if (session != null) {
            reserveAndEnter(session, request);
            return;
        }

        startingByKit.put(kitId, request);
        arenaService.reserve("team_ffa", kitId, 1, 1)
                .whenComplete((lease, exception) -> onMain(() ->
                        handleReservation(request, lease, exception)));
    }

    public void leave(Player player) {
        UUID playerId = player.getUniqueId();
        JoinRequest joining = joiningByPlayer.get(playerId);
        if (joining != null) {
            joining.cancelled = true;
            sendTeam(joining.members, "team-ffa-cancelled");
            return;
        }
        Participant participant = participants.get(playerId);
        if (participant == null || participant.leaving) {
            send(player, "team-ffa-not-in-session");
            return;
        }
        participant.leaving = true;
        kitService.leaveSession(player).whenComplete((restored, exception) -> onMain(() -> {
            if (exception != null || !Boolean.TRUE.equals(restored)) {
                if (player.isOnline()) {
                    participant.leaving = false;
                    if (exception != null) {
                        plugin.getLogger().log(Level.SEVERE, "Could not restore team-FFA state for "
                                + playerId, exception);
                    }
                    send(player, "ffa-leave-failed");
                    return;
                }
            }
            removeParticipant(playerId, participant);
            if (player.isOnline()) {
                send(player, "team-ffa-left");
            }
        }));
    }

    public boolean isInTeamFfa(UUID playerId) {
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
                && attacker.session == victim.session && !attacker.session.recoveryFailed
                && attacker.team != victim.team;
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
                && killerParticipant.session == victimParticipant.session
                && killerParticipant.team != victimParticipant.team;
        UUID killerId = credited && killer != null ? killer.getUniqueId() : null;
        String killerName = credited && killer != null ? killer.getName() : null;
        plugin.getDatabaseService().recordFfaElimination(
                        "team_ffa", killerId, killerName, victim.getUniqueId(), victim.getName(),
                        victimParticipant.session.kitId)
                .whenComplete((ignored, exception) -> {
                    if (exception != null) {
                        plugin.getLogger().log(Level.SEVERE,
                                "Could not record team-FFA elimination for " + victim.getUniqueId(), exception);
                    }
                });
        if (credited && killer != null) {
            send(killer, "team-ffa-kill");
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
            plugin.getLogger().severe("Team-FFA spawn disappeared for player " + player.getUniqueId());
            leave(player);
            return;
        }
        event.setRespawnLocation(spawn);
        Bukkit.getScheduler().runTask(plugin, () -> {
            Participant current = participants.get(player.getUniqueId());
            if (player.isOnline() && current == participant && !participant.leaving
                    && !kitService.apply(player, participant.session.kitId, "team_ffa")) {
                plugin.getLogger().severe("Could not reapply team-FFA kit '" + participant.session.kitId
                        + "' to " + player.getUniqueId());
                leave(player);
            }
        });
    }

    public void handleQuit(Player player) {
        UUID playerId = player.getUniqueId();
        JoinRequest request = joiningByPlayer.get(playerId);
        if (request != null) {
            request.cancelled = true;
        }
        Participant participant = participants.get(playerId);
        if (participant != null) {
            removeParticipant(playerId, participant);
        }
    }

    public void handlePlayerStateRestored(UUID playerId) {
        TeamFfaSession session = recoverySessionByPlayer.remove(playerId);
        if (session == null) {
            return;
        }
        recoveryBlockedPlayers.remove(playerId);
        session.recoveryPending.remove(playerId);
        if (!session.recoveryPending.isEmpty()) {
            return;
        }
        session.recoveryFailed = false;
        closeIfEmpty(session);
    }

    public void close() {
        sessionsByKit.clear();
        participants.clear();
        joiningByPlayer.clear();
        pendingPlayers.clear();
        recoveryBlockedPlayers.clear();
        recoverySessionByPlayer.clear();
        startingByKit.clear();
    }

    private void handleReservation(
            JoinRequest request,
            java.util.Optional<ArenaService.ArenaLease> lease,
            Throwable exception
    ) {
        String kitId = request.kitId;
        if (exception != null) {
            clearStarting(request);
            releaseRequest(request, null, false);
            plugin.getLogger().log(Level.SEVERE, "Could not reserve a team-FFA arena for kit " + kitId, exception);
            sendTeam(request.members, "ffa-start-failed");
            return;
        }
        if (lease.isEmpty()) {
            clearStarting(request);
            releaseRequest(request, null, false);
            sendTeam(request.members, "ffa-no-arena");
            return;
        }
        if (request.cancelled || !requestStillValid(request)) {
            clearStarting(request);
            releaseRequest(request, null, false);
            resetUnusedReservation(lease.get());
            return;
        }

        arenaService.markInUse(lease.get()).whenComplete((marked, markException) -> onMain(() -> {
            if (markException != null || !Boolean.TRUE.equals(marked)) {
                clearStarting(request);
                releaseRequest(request, null, false);
                if (markException != null) {
                    plugin.getLogger().log(Level.SEVERE, "Could not activate team-FFA arena", markException);
                }
                sendTeam(request.members, "ffa-start-failed");
                return;
            }
            if (request.cancelled || !requestStillValid(request)) {
                clearStarting(request);
                releaseRequest(request, null, false);
                resetUnusedReservation(lease.get());
                return;
            }
            int capacity = Math.min(maximumPlayers, arenaService.getSpawnCapacity(lease.get(), 1));
            if (capacity < request.members.size()) {
                clearStarting(request);
                releaseRequest(request, null, false);
                resetUnusedReservation(lease.get());
                sendTeam(request.members, "team-ffa-full");
                return;
            }

            TeamFfaSession session = new TeamFfaSession(kitId, lease.get(), capacity);
            sessionsByKit.put(kitId, session);
            clearStarting(request);
            reserveAndEnter(session, request);
        }));
    }

    private void reserveAndEnter(TeamFfaSession session, JoinRequest request) {
        if (session.closed || session.recoveryFailed || sessionsByKit.get(session.kitId) != session
                || request.cancelled || !requestStillValid(request)) {
            releaseRequest(request, session, false);
            sendTeam(request.members, "team-ffa-player-unavailable");
            closeIfEmpty(session);
            return;
        }
        if (session.freeSlots.size() < request.members.size()) {
            releaseRequest(request, session, false);
            sendTeam(request.members, "team-ffa-full");
            return;
        }
        for (UUID playerId : request.members) {
            int spawnIndex = session.freeSlots.pollFirst();
            request.spawnIndexes.put(playerId, spawnIndex);
            session.reservedSlots.put(playerId, spawnIndex);
            joiningByPlayer.put(playerId, request);
        }

        Map<UUID, CompletableFuture<Boolean>> entries = new HashMap<>();
        RuntimeException setupException = null;
        try {
            for (UUID playerId : request.members) {
                Player player = Bukkit.getPlayer(playerId);
                if (player == null || !player.isOnline()) {
                    request.cancelled = true;
                    break;
                }
                entries.put(playerId, kitService.enterSession(player, session.kitId, "team_ffa"));
            }
        } catch (RuntimeException exception) {
            setupException = exception;
        }
        request.entryFutures.putAll(entries);
        request.setupException = setupException;
        CompletableFuture.allOf(entries.values().toArray(CompletableFuture[]::new))
                .whenComplete((ignored, exception) -> onMain(() ->
                        finishJoin(session, request, exception)));
    }

    private void finishJoin(TeamFfaSession session, JoinRequest request, Throwable entryException) {
        for (Map.Entry<UUID, CompletableFuture<Boolean>> entry : request.entryFutures.entrySet()) {
            CompletableFuture<Boolean> future = entry.getValue();
            if (!future.isCompletedExceptionally() && !future.isCancelled()
                    && Boolean.TRUE.equals(future.getNow(false))) {
                request.enteredPlayers.add(entry.getKey());
            }
        }
        if (entryException != null) {
            plugin.getLogger().log(Level.SEVERE, "Team-FFA player setup failed", entryException);
        }
        if (request.setupException != null) {
            plugin.getLogger().log(Level.SEVERE, "Could not initialize a team-FFA player", request.setupException);
        }
        if (entryException != null || request.setupException != null || request.cancelled
                || !requestStillValid(request) || request.enteredPlayers.size() != request.members.size()) {
            rollbackJoin(session, request);
            return;
        }

        for (UUID playerId : request.members) {
            int spawnIndex = request.spawnIndexes.get(playerId);
            Location spawn = arenaService.getSpawnLocation(session.lease, 1, spawnIndex).orElse(null);
            Player player = Bukkit.getPlayer(playerId);
            if (spawn == null || player == null || !player.isOnline() || !player.teleport(spawn)) {
                rollbackJoin(session, request);
                return;
            }
        }

        Team team = session.teams.computeIfAbsent(request.partyId,
                ignored -> new Team(request.partyId, request.members));
        for (UUID playerId : request.members) {
            int spawnIndex = request.spawnIndexes.get(playerId);
            session.reservedSlots.remove(playerId);
            session.playerIds.add(playerId);
            team.playerIds.add(playerId);
            participants.put(playerId, new Participant(session, team, spawnIndex));
            joiningByPlayer.remove(playerId, request);
            pendingPlayers.remove(playerId);
        }
        sendTeam(request.members, "team-ffa-joined");
    }

    private void rollbackJoin(TeamFfaSession session, JoinRequest request) {
        Map<UUID, CompletableFuture<Boolean>> restores = new HashMap<>();
        for (UUID playerId : request.enteredPlayers) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && player.isOnline()) {
                restores.put(playerId, kitService.leaveSession(player));
            }
        }
        for (Map.Entry<UUID, CompletableFuture<Boolean>> entry : request.entryFutures.entrySet()) {
            if (entry.getValue().isCompletedExceptionally() && !request.enteredPlayers.contains(entry.getKey())) {
                Player player = Bukkit.getPlayer(entry.getKey());
                if (player != null && player.isOnline()) {
                    restores.put(entry.getKey(), kitService.leaveSession(player));
                }
            }
        }
        CompletableFuture.allOf(restores.values().toArray(CompletableFuture[]::new))
                .whenComplete((ignored, exception) -> onMain(() -> {
                    Set<UUID> failedPlayers = new HashSet<>();
                    for (Map.Entry<UUID, CompletableFuture<Boolean>> entry : restores.entrySet()) {
                        CompletableFuture<Boolean> future = entry.getValue();
                        if (future.isCompletedExceptionally() || future.isCancelled()
                                || !Boolean.TRUE.equals(future.getNow(false))) {
                            failedPlayers.add(entry.getKey());
                        }
                    }
                    if (exception != null) {
                        plugin.getLogger().log(Level.SEVERE, "Could not restore a team-FFA join attempt", exception);
                    }

                    releaseRequest(request, session, failedPlayers.isEmpty());
                    if (!failedPlayers.isEmpty()) {
                        session.closed = true;
                        session.recoveryFailed = true;
                        sessionsByKit.remove(session.kitId, session);
                        for (UUID playerId : failedPlayers) {
                            recoveryBlockedPlayers.add(playerId);
                            recoverySessionByPlayer.put(playerId, session);
                            session.recoveryPending.add(playerId);
                        }
                        sendTeam(request.members, "team-ffa-recovery-required");
                    } else {
                        sendTeam(request.members, "ffa-entry-rolled-back");
                        closeIfEmpty(session);
                    }
                }));
    }

    private void lockRequest(JoinRequest request) {
        for (UUID playerId : request.members) {
            joiningByPlayer.put(playerId, request);
            pendingPlayers.add(playerId);
        }
    }

    private void releaseRequest(JoinRequest request, TeamFfaSession session, boolean returnSlots) {
        for (UUID playerId : request.members) {
            joiningByPlayer.remove(playerId, request);
            pendingPlayers.remove(playerId);
            Integer spawnIndex = request.spawnIndexes.remove(playerId);
            if (session != null) {
                session.reservedSlots.remove(playerId);
                if (returnSlots && spawnIndex != null && !session.freeSlots.contains(spawnIndex)) {
                    session.freeSlots.add(spawnIndex);
                }
            }
        }
    }

    private void removeParticipant(UUID playerId, Participant participant) {
        if (!participants.remove(playerId, participant)) {
            return;
        }
        TeamFfaSession session = participant.session;
        session.playerIds.remove(playerId);
        participant.team.playerIds.remove(playerId);
        session.freeSlots.add(participant.spawnIndex);
        if (participant.team.playerIds.isEmpty()) {
            session.teams.remove(participant.team.id, participant.team);
        }
        closeIfEmpty(session);
    }

    private void closeIfEmpty(TeamFfaSession session) {
        if (session.resetting || session.recoveryFailed
                || !session.playerIds.isEmpty() || !session.reservedSlots.isEmpty()) {
            return;
        }
        session.closed = true;
        session.resetting = true;
        sessionsByKit.remove(session.kitId, session);
        arenaService.reset(session.lease).whenComplete((ignored, exception) -> {
            if (exception != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "Could not reset team-FFA arena " + session.lease.arenaId(), exception);
            }
        });
    }

    private boolean requestStillValid(JoinRequest request) {
        PartyService.PartyView current = partyService.getParty(request.leaderId);
        return current != null && current.id().equals(request.partyId)
                && current.leaderId().equals(request.leaderId)
                && new HashSet<>(current.members()).equals(new HashSet<>(request.members))
                && allOnline(request.members);
    }

    private boolean allOnline(List<UUID> playerIds) {
        return playerIds.stream().allMatch(playerId -> {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline();
        });
    }

    private void clearStarting(JoinRequest request) {
        startingByKit.remove(request.kitId, request);
    }

    private void resetUnusedReservation(ArenaService.ArenaLease lease) {
        arenaService.reset(lease).whenComplete((ignored, exception) -> {
            if (exception != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "Could not release unused team-FFA arena " + lease.arenaId(), exception);
            }
        });
    }

    private void sendTeam(List<UUID> players, String key) {
        for (UUID playerId : players) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && player.isOnline()) {
                send(player, key);
            }
        }
    }

    private void send(Player player, String key) {
        player.sendMessage(plugin.message(key));
    }

    private void onMain(Runnable operation) {
        try {
            if (Bukkit.isPrimaryThread()) {
                operation.run();
            } else {
                Bukkit.getScheduler().runTask(plugin, operation);
            }
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not schedule team-FFA operation", exception);
        }
    }

    private static final class JoinRequest {
        private final UUID leaderId;
        private final UUID partyId;
        private final List<UUID> members;
        private final String kitId;
        private final Map<UUID, Integer> spawnIndexes = new HashMap<>();
        private final Map<UUID, CompletableFuture<Boolean>> entryFutures = new HashMap<>();
        private final Set<UUID> enteredPlayers = new HashSet<>();
        private RuntimeException setupException;
        private boolean cancelled;

        private JoinRequest(PartyService.PartyView party, String kitId) {
            leaderId = party.leaderId();
            partyId = party.id();
            members = List.copyOf(party.members());
            this.kitId = kitId;
        }
    }

    private static final class TeamFfaSession {
        private final String kitId;
        private final ArenaService.ArenaLease lease;
        private final Set<UUID> playerIds = new HashSet<>();
        private final Map<UUID, Integer> reservedSlots = new HashMap<>();
        private final Map<UUID, Team> teams = new HashMap<>();
        private final TreeSet<Integer> freeSlots = new TreeSet<>();
        private final Set<UUID> recoveryPending = new HashSet<>();
        private boolean closed;
        private boolean resetting;
        private boolean recoveryFailed;

        private TeamFfaSession(String kitId, ArenaService.ArenaLease lease, int capacity) {
            this.kitId = kitId;
            this.lease = lease;
            for (int index = 0; index < capacity; index++) {
                freeSlots.add(index);
            }
        }
    }

    private static final class Team {
        private final UUID id;
        private final Set<UUID> playerIds = new HashSet<>();

        private Team(UUID id, List<UUID> memberIds) {
            this.id = id;
            playerIds.addAll(memberIds);
        }
    }

    private static final class Participant {
        private final TeamFfaSession session;
        private final Team team;
        private final int spawnIndex;
        private boolean leaving;

        private Participant(TeamFfaSession session, Team team, int spawnIndex) {
            this.session = session;
            this.team = team;
            this.spawnIndex = spawnIndex;
        }
    }
}

package com.pvp.practice.match;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.arena.ArenaService;
import com.pvp.practice.database.DatabaseService;
import com.pvp.practice.kit.KitService;
import com.pvp.practice.party.PartyService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.logging.Level;

public final class TeamDuelService {
    private final PracticeTournamentPlugin plugin;
    private final ArenaService arenaService;
    private final KitService kitService;
    private final PartyService partyService;
    private final DuelService duelService;
    private final long invitationLifetimeMillis;
    private final Map<UUID, TeamInvitation> invitationsByTargetLeader = new HashMap<>();
    private final Map<UUID, TeamMatch> matchesByPlayer = new HashMap<>();
    private final Set<UUID> pendingPlayers = new HashSet<>();
    private final BukkitTask expirationTask;

    public TeamDuelService(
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
        long seconds = plugin.getConfig().getLong("duel.invitation-expiry-seconds", 60L);
        invitationLifetimeMillis = Math.min(3600L, Math.max(5L, seconds)) * 1000L;
        expirationTask = plugin.getServer().getScheduler().runTaskTimer(
                plugin, this::expireInvitations, 20L, 20L);
    }

    public void challenge(Player challenger, Player target, String rawKitId) {
        UUID challengerId = challenger.getUniqueId();
        UUID targetId = target.getUniqueId();
        if (challengerId.equals(targetId)) {
            send(challenger, "duel-self");
            return;
        }
        PartyService.PartyView challengerParty = partyService.getParty(challengerId);
        PartyService.PartyView targetParty = partyService.getParty(targetId);
        if (challengerParty == null || !challengerParty.leaderId().equals(challengerId)
                || targetParty == null || !targetParty.leaderId().equals(targetId)) {
            send(challenger, "team-duel-leaders-only");
            return;
        }
        if (challengerParty.members().size() != targetParty.members().size()
                || (challengerParty.members().size() != 2 && challengerParty.members().size() != 3)) {
            send(challenger, "team-duel-size-mismatch");
            return;
        }
        Set<UUID> participants = new HashSet<>(challengerParty.members());
        if (!targetParty.members().stream().allMatch(participants::add)) {
            send(challenger, "team-duel-same-party");
            return;
        }
        String modeId = challengerParty.members().size() + "v" + targetParty.members().size();
        String kitId = rawKitId.trim().toLowerCase(java.util.Locale.ROOT);
        if (!kitService.isCompatible(kitId, modeId)) {
            send(challenger, "team-duel-invalid-kit");
            return;
        }
        if (invitationsByTargetLeader.containsKey(targetId)
                || participants.stream().anyMatch(id -> !isOnline(id) || duelService.isBusy(id))) {
            send(challenger, "duel-busy");
            return;
        }

        TeamInvitation invitation = new TeamInvitation(
                challengerId,
                targetId,
                challengerParty.id(),
                targetParty.id(),
                challengerParty.members(),
                targetParty.members(),
                modeId,
                kitId,
                System.currentTimeMillis() + invitationLifetimeMillis
        );
        invitationsByTargetLeader.put(targetId, invitation);
        pendingPlayers.addAll(participants);
        notifyTeam(invitation.teamOne, "team-duel-challenge-sent",
                target.getName() + " (" + modeId + ", " + kitId + ")");
        notifyTeam(invitation.teamTwo, "team-duel-challenge-received",
                challenger.getName() + " (" + modeId + ", " + kitId + ")");
    }

    public void accept(Player targetLeader) {
        TeamInvitation invitation = invitationsByTargetLeader.get(targetLeader.getUniqueId());
        if (invitation == null || invitation.expiresAtMillis <= System.currentTimeMillis()) {
            removeInvitation(invitation);
            send(targetLeader, "duel-invitation-missing");
            return;
        }
        if (invitation.accepted) {
            send(targetLeader, "duel-busy");
            return;
        }
        if (!partiesStillMatch(invitation) || !allOnline(invitation.allPlayers())) {
            removeInvitation(invitation);
            notifyTeam(invitation.allPlayers(), "team-duel-player-unavailable", "");
            return;
        }
        invitation.accepted = true;
        reserveAndStart(invitation);
    }

    public void deny(Player targetLeader) {
        TeamInvitation invitation = invitationsByTargetLeader.get(targetLeader.getUniqueId());
        if (invitation == null) {
            send(targetLeader, "duel-invitation-missing");
            return;
        }
        removeInvitation(invitation);
        notifyTeam(invitation.allPlayers(), "team-duel-declined", "");
    }

    public boolean isBusy(UUID playerId) {
        return pendingPlayers.contains(playerId) || matchesByPlayer.containsKey(playerId);
    }

    public boolean isInMatch(UUID playerId) {
        return matchesByPlayer.containsKey(playerId);
    }

    public boolean isEnding(UUID playerId) {
        TeamMatch match = matchesByPlayer.get(playerId);
        return match != null && (match.ending || match.eliminated.contains(playerId));
    }

    public boolean isMovementAllowed(UUID playerId, Location destination) {
        TeamMatch match = matchesByPlayer.get(playerId);
        return match == null || match.initializing || match.ending
                || arenaService.containsLocation(match.lease, destination);
    }

    public boolean canDamage(UUID attackerId, UUID victimId) {
        TeamMatch attackerMatch = matchesByPlayer.get(attackerId);
        TeamMatch victimMatch = matchesByPlayer.get(victimId);
        if (attackerMatch == null || attackerMatch != victimMatch || attackerId.equals(victimId)
                || attackerMatch.ending || attackerMatch.initializing
                || attackerMatch.eliminated.contains(attackerId)
                || attackerMatch.eliminated.contains(victimId)) {
            return false;
        }
        return attackerMatch.teamOf(attackerId) != attackerMatch.teamOf(victimId);
    }

    public void handleDeath(Player defeated) {
        TeamMatch match = matchesByPlayer.get(defeated.getUniqueId());
        if (match == null || match.finalizing) {
            return;
        }
        if (match.initializing || !match.started) {
            match.abort = true;
            return;
        }
        UUID defeatedId = defeated.getUniqueId();
        if (!match.eliminated.add(defeatedId)) {
            return;
        }
        match.deaths.put(defeatedId, match.deaths.getOrDefault(defeatedId, 0) + 1);
        Player killer = defeated.getKiller();
        if (killer != null && canDamage(killer.getUniqueId(), defeatedId)) {
            UUID killerId = killer.getUniqueId();
            match.kills.put(killerId, match.kills.getOrDefault(killerId, 0) + 1);
        }
    }

    public void handleRespawn(Player player, org.bukkit.event.player.PlayerRespawnEvent event) {
        TeamMatch match = matchesByPlayer.get(player.getUniqueId());
        if (match == null || match.initializing || match.finalizing
                || !match.eliminated.contains(player.getUniqueId())) {
            return;
        }
        int team = match.teamOf(player.getUniqueId());
        int playerIndex = match.players(team).indexOf(player.getUniqueId());
        Location spawn = arenaService.getSpawnLocation(match.lease, team, playerIndex).orElse(null);
        if (spawn == null) {
            plugin.getLogger().severe("Team duel respawn is missing for player " + player.getUniqueId());
            match.started = false;
            finish(match, 0);
            return;
        }
        event.setRespawnLocation(spawn);
        int winner = winningTeam(match);
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline() || matchesByPlayer.get(player.getUniqueId()) != match
                    || match.finalizing) {
                return;
            }
            if (winner >= 0) {
                finish(match, winner);
            } else {
                player.setGameMode(GameMode.SPECTATOR);
            }
        });
    }

    public void handleQuit(Player quitter) {
        UUID playerId = quitter.getUniqueId();
        for (TeamInvitation invitation : List.copyOf(invitationsByTargetLeader.values())) {
            if (invitation.allPlayers().contains(playerId)) {
                removeInvitation(invitation);
                invitation.allPlayers().stream()
                        .filter(id -> !id.equals(playerId))
                        .forEach(id -> notifyOnline(id, "team-duel-player-unavailable"));
            }
        }

        TeamMatch match = matchesByPlayer.get(playerId);
        if (match == null || match.finalizing) {
            return;
        }
        if (match.initializing || !match.started) {
            match.abort = true;
            return;
        }
        match.eliminated.add(playerId);
        int winner = winningTeam(match);
        if (winner >= 0) {
            finish(match, winner);
        }
    }

    public void handlePlayerStateRestored(UUID playerId) {
        TeamMatch match = matchesByPlayer.get(playerId);
        if (match == null || !match.finalizing || !match.enteredPlayers.contains(playerId)) {
            return;
        }
        match.restoredPlayers.add(playerId);
        completeRecoveryIfPossible(match);
    }

    public void close() {
        expirationTask.cancel();
        invitationsByTargetLeader.clear();
        pendingPlayers.clear();
        matchesByPlayer.clear();
    }

    private void reserveAndStart(TeamInvitation invitation) {
        arenaService.reserve(invitation.modeId, invitation.kitId, invitation.teamOne.size(), 2)
                .whenComplete((lease, exception) -> onMain(() -> {
                    if (exception != null) {
                        plugin.getLogger().log(Level.SEVERE, "Could not reserve a team-duel arena", exception);
                        removeInvitation(invitation);
                        notifyTeam(invitation.allPlayers(), "duel-start-failed", "");
                        return;
                    }
                    if (lease.isEmpty()) {
                        removeInvitation(invitation);
                        notifyTeam(invitation.allPlayers(), "team-duel-no-arena", "");
                        return;
                    }
                    if (!pendingPlayers.containsAll(invitation.allPlayers())
                            || !allOnline(invitation.allPlayers())) {
                        removeInvitation(invitation);
                        resetUnusedReservation(lease.get());
                        return;
                    }
                    arenaService.markInUse(lease.get()).whenComplete((marked, markException) -> onMain(() -> {
                        if (markException != null || !Boolean.TRUE.equals(marked)) {
                            if (markException != null) {
                                plugin.getLogger().log(Level.SEVERE,
                                        "Could not persist team-duel arena activation", markException);
                            }
                            removeInvitation(invitation);
                            notifyTeam(invitation.allPlayers(), "duel-start-failed", "");
                            return;
                        }
                        if (!pendingPlayers.containsAll(invitation.allPlayers())
                                || !allOnline(invitation.allPlayers())) {
                            removeInvitation(invitation);
                            resetUnusedReservation(lease.get());
                            return;
                        }
                        beginReservedMatch(invitation, lease.get());
                    }));
                }));
    }

    private void beginReservedMatch(TeamInvitation invitation, ArenaService.ArenaLease lease) {
        TeamMatch match = new TeamMatch(lease, invitation);
        for (UUID playerId : match.allPlayers()) {
            matchesByPlayer.put(playerId, match);
        }
        removeInvitation(invitation);

        Map<UUID, CompletableFuture<Boolean>> entries = new HashMap<>();
        try {
            for (UUID playerId : match.allPlayers()) {
                Player player = Bukkit.getPlayer(playerId);
                if (player == null || !player.isOnline()) {
                    match.abort = true;
                    continue;
                }
                entries.put(playerId, kitService.enterSession(player, match.kitId, match.modeId));
            }
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not initialize team-duel player state", exception);
            match.initializing = false;
            finish(match, 0);
            return;
        }
        CompletableFuture<?>[] entryFutures = entries.values().toArray(CompletableFuture[]::new);
        CompletableFuture.allOf(entryFutures).whenComplete((ignored, exception) -> onMain(() -> {
            for (Map.Entry<UUID, CompletableFuture<Boolean>> entry : entries.entrySet()) {
                CompletableFuture<Boolean> future = entry.getValue();
                if (!future.isCompletedExceptionally() && !future.isCancelled()
                        && Boolean.TRUE.equals(future.getNow(false))) {
                    match.enteredPlayers.add(entry.getKey());
                }
            }
            match.initializing = false;
            if (exception != null) {
                plugin.getLogger().log(Level.SEVERE, "Team-duel player setup failed", exception);
                finish(match, 0);
                return;
            }
            if (match.abort || !allOnline(match.allPlayers())
                    || match.enteredPlayers.size() != match.allPlayers().size()) {
                finish(match, 0);
                return;
            }

            for (int team = 1; team <= 2; team++) {
                List<UUID> players = match.players(team);
                for (int index = 0; index < players.size(); index++) {
                    UUID playerId = players.get(index);
                    Player player = Bukkit.getPlayer(playerId);
                    Location spawn = arenaService.getSpawnLocation(lease, team, index).orElse(null);
                    if (player == null || !player.isOnline() || spawn == null || !player.teleport(spawn)) {
                        finish(match, 0);
                        return;
                    }
                }
            }
            match.started = true;
            notifyTeam(match.teamOne, "team-duel-started", "");
            notifyTeam(match.teamTwo, "team-duel-started", "");
        }));
    }

    private void finish(TeamMatch match, int winnerTeam) {
        if (match.finalizing) {
            return;
        }
        match.ending = true;
        match.finalizing = true;
        if (match.started) {
            List<DatabaseService.MatchResult> results = new ArrayList<>();
            for (UUID playerId : match.allPlayers()) {
                int team = match.teamOf(playerId);
                int outcome = winnerTeam == 0 ? 0 : (team == winnerTeam ? 1 : -1);
                results.add(new DatabaseService.MatchResult(
                        playerId,
                        match.playerNames.get(playerId),
                        match.kills.getOrDefault(playerId, 0),
                        match.deaths.getOrDefault(playerId, 0),
                        outcome
                ));
            }
            plugin.getDatabaseService().recordMatchResults(match.modeId, match.kitId, results)
                    .whenComplete((ignored, exception) -> {
                        if (exception != null) {
                            plugin.getLogger().log(Level.SEVERE, "Could not record team-duel statistics", exception);
                        }
                    });
            if (winnerTeam == 0) {
                notifyTeam(match.allPlayers(), "team-duel-ended", "");
            } else {
                notifyTeam(match.players(winnerTeam), "team-duel-won", "");
                notifyTeam(match.players(winnerTeam == 1 ? 2 : 1), "team-duel-lost", "");
            }
        } else {
            notifyTeam(match.allPlayers(), "duel-start-failed", "");
        }

        Map<UUID, CompletableFuture<Boolean>> restoreFutures = new HashMap<>();
        for (UUID playerId : match.enteredPlayers) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                continue;
            }
            CompletableFuture<Boolean> playerRestore = kitService.leaveSession(player).thenApply(success -> {
                if (!Boolean.TRUE.equals(success)) {
                    throw new CompletionException(new IllegalStateException(
                            "Saved player state was not restored for " + playerId));
                }
                return true;
            });
            restoreFutures.put(playerId, playerRestore);
        }
        CompletableFuture.allOf(restoreFutures.values().toArray(CompletableFuture[]::new))
                .whenComplete((ignored, restoreException) -> onMain(() -> {
            for (Map.Entry<UUID, CompletableFuture<Boolean>> entry : restoreFutures.entrySet()) {
                CompletableFuture<Boolean> future = entry.getValue();
                if (!future.isCompletedExceptionally() && !future.isCancelled()
                        && Boolean.TRUE.equals(future.getNow(false))) {
                    match.restoredPlayers.add(entry.getKey());
                }
            }
            if (restoreException != null) {
                if (match.cleanupStarted) {
                    return;
                }
                plugin.getLogger().log(Level.SEVERE,
                        "Could not restore a team-duel participant; arena remains unavailable",
                        restoreException);
                notifyTeam(match.allPlayers(), "team-duel-recovery-required", "");
                return;
            }
            completeRecoveryIfPossible(match);
        }));
    }

    private void completeRecoveryIfPossible(TeamMatch match) {
        if (match.cleanupStarted || !match.finalizing) {
            return;
        }
        for (UUID playerId : match.enteredPlayers) {
            if (isOnline(playerId) && !match.restoredPlayers.contains(playerId)) {
                return;
            }
        }
        match.cleanupStarted = true;
        for (UUID playerId : match.allPlayers()) {
            matchesByPlayer.remove(playerId, match);
        }
        arenaService.reset(match.lease).whenComplete((reset, resetException) -> {
            if (resetException != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "Could not reset arena after team duel " + match.lease.arenaId(), resetException);
            }
        });
    }

    private int winningTeam(TeamMatch match) {
        int teamOneAlive = match.aliveCount(1);
        int teamTwoAlive = match.aliveCount(2);
        if (teamOneAlive == 0 && teamTwoAlive == 0) {
            return 0;
        }
        if (teamOneAlive == 0) {
            return 2;
        }
        if (teamTwoAlive == 0) {
            return 1;
        }
        return -1;
    }

    private boolean partiesStillMatch(TeamInvitation invitation) {
        return sameParty(invitation.challengerLeader, invitation.challengerPartyId, invitation.teamOne)
                && sameParty(invitation.targetLeader, invitation.targetPartyId, invitation.teamTwo);
    }

    private boolean sameParty(UUID leaderId, UUID expectedPartyId, List<UUID> members) {
        PartyService.PartyView party = partyService.getParty(leaderId);
        return party != null && party.id().equals(expectedPartyId) && party.leaderId().equals(leaderId)
                && new HashSet<>(party.members()).equals(new HashSet<>(members));
    }

    private boolean allOnline(List<UUID> players) {
        return players.stream().allMatch(this::isOnline);
    }

    private boolean isOnline(UUID playerId) {
        Player player = Bukkit.getPlayer(playerId);
        return player != null && player.isOnline();
    }

    private void expireInvitations() {
        long now = System.currentTimeMillis();
        for (TeamInvitation invitation : List.copyOf(invitationsByTargetLeader.values())) {
            if (!invitation.accepted && invitation.expiresAtMillis <= now) {
                removeInvitation(invitation);
                notifyTeam(invitation.allPlayers(), "team-duel-invitation-expired", "");
            }
        }
    }

    private void removeInvitation(TeamInvitation invitation) {
        if (invitation == null) {
            return;
        }
        invitationsByTargetLeader.remove(invitation.targetLeader, invitation);
        pendingPlayers.removeAll(invitation.allPlayers());
    }

    private void resetUnusedReservation(ArenaService.ArenaLease lease) {
        arenaService.reset(lease).whenComplete((ignored, exception) -> {
            if (exception != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "Could not release unused team-duel arena " + lease.arenaId(), exception);
            }
        });
    }

    private void notifyTeam(List<UUID> players, String messageKey, String detail) {
        for (UUID playerId : players) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && player.isOnline()) {
                Component message = plugin.message(messageKey);
                if (!detail.isBlank()) {
                    message = message.append(Component.text(" " + detail, NamedTextColor.GRAY));
                }
                player.sendMessage(message);
            }
        }
    }

    private void notifyOnline(UUID playerId, String messageKey) {
        Player player = Bukkit.getPlayer(playerId);
        if (player != null && player.isOnline()) {
            send(player, messageKey);
        }
    }

    private void send(Player player, String messageKey) {
        player.sendMessage(plugin.message(messageKey));
    }

    private void onMain(Runnable action) {
        try {
            if (Bukkit.isPrimaryThread()) {
                action.run();
            } else {
                Bukkit.getScheduler().runTask(plugin, action);
            }
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not schedule team-duel state transition", exception);
        }
    }

    private static final class TeamInvitation {
        private final UUID challengerLeader;
        private final UUID targetLeader;
        private final UUID challengerPartyId;
        private final UUID targetPartyId;
        private final List<UUID> teamOne;
        private final List<UUID> teamTwo;
        private final String modeId;
        private final String kitId;
        private final long expiresAtMillis;
        private boolean accepted;

        private TeamInvitation(
                UUID challengerLeader,
                UUID targetLeader,
                UUID challengerPartyId,
                UUID targetPartyId,
                List<UUID> teamOne,
                List<UUID> teamTwo,
                String modeId,
                String kitId,
                long expiresAtMillis
        ) {
            this.challengerLeader = challengerLeader;
            this.targetLeader = targetLeader;
            this.challengerPartyId = challengerPartyId;
            this.targetPartyId = targetPartyId;
            this.teamOne = List.copyOf(teamOne);
            this.teamTwo = List.copyOf(teamTwo);
            this.modeId = modeId;
            this.kitId = kitId;
            this.expiresAtMillis = expiresAtMillis;
        }

        private List<UUID> allPlayers() {
            List<UUID> players = new ArrayList<>(teamOne);
            players.addAll(teamTwo);
            return players;
        }
    }

    private static final class TeamMatch {
        private final ArenaService.ArenaLease lease;
        private final List<UUID> teamOne;
        private final List<UUID> teamTwo;
        private final String modeId;
        private final String kitId;
        private final Map<UUID, String> playerNames = new HashMap<>();
        private final Map<UUID, Integer> kills = new HashMap<>();
        private final Map<UUID, Integer> deaths = new HashMap<>();
        private final Set<UUID> eliminated = new HashSet<>();
        private final Set<UUID> enteredPlayers = new HashSet<>();
        private final Set<UUID> restoredPlayers = new HashSet<>();
        private boolean initializing = true;
        private boolean abort;
        private boolean started;
        private boolean ending;
        private boolean finalizing;
        private boolean cleanupStarted;

        private TeamMatch(ArenaService.ArenaLease lease, TeamInvitation invitation) {
            this.lease = lease;
            teamOne = invitation.teamOne;
            teamTwo = invitation.teamTwo;
            modeId = invitation.modeId;
            kitId = invitation.kitId;
            for (UUID playerId : allPlayers()) {
                Player player = Bukkit.getPlayer(playerId);
                playerNames.put(playerId, player == null ? playerId.toString() : player.getName());
            }
        }

        private List<UUID> allPlayers() {
            List<UUID> players = new ArrayList<>(teamOne);
            players.addAll(teamTwo);
            return players;
        }

        private List<UUID> players(int team) {
            return team == 1 ? teamOne : teamTwo;
        }

        private int teamOf(UUID playerId) {
            return teamOne.contains(playerId) ? 1 : 2;
        }

        private int aliveCount(int team) {
            return (int) players(team).stream().filter(playerId -> !eliminated.contains(playerId)).count();
        }
    }
}

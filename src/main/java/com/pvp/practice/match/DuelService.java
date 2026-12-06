package com.pvp.practice.match;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.arena.ArenaService;
import com.pvp.practice.kit.KitService;
import com.pvp.practice.tournament.TournamentService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.HashSet;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

public final class DuelService {
    private final PracticeTournamentPlugin plugin;
    private final ArenaService arenaService;
    private final KitService kitService;
    private final long invitationLifetimeMillis;
    private final Map<UUID, DuelInvitation> invitations = new HashMap<>();
    private final Map<UUID, Match> matchesByPlayer = new HashMap<>();
    private final Set<UUID> pendingPlayers = new HashSet<>();
    private final Map<String, Deque<UUID>> queuesByKit = new HashMap<>();
    private final Map<UUID, String> queueByPlayer = new HashMap<>();
    private final Map<UUID, DuelInvitation> queuePairByPlayer = new HashMap<>();
    private final Map<UUID, DuelInvitation> tournamentPairByPlayer = new HashMap<>();
    private final BukkitTask expirationTask;

    public DuelService(
            PracticeTournamentPlugin plugin,
            ArenaService arenaService,
            KitService kitService
    ) {
        this.plugin = plugin;
        this.arenaService = arenaService;
        this.kitService = kitService;
        long seconds = plugin.getConfig().getLong("duel.invitation-expiry-seconds", 60L);
        invitationLifetimeMillis = Math.min(3600L, Math.max(5L, seconds)) * 1000L;
        expirationTask = plugin.getServer().getScheduler().runTaskTimer(
                plugin, this::expireInvitations, 20L, 20L);
    }

    public void challenge(Player challenger, Player target, String kitId) {
        if (challenger.equals(target)) {
            send(challenger, "duel-self");
            return;
        }
        if (isBusy(challenger.getUniqueId()) || isBusy(target.getUniqueId())) {
            send(challenger, "duel-busy");
            return;
        }
        if (!kitService.isCompatible(kitId, "1v1")) {
            send(challenger, "duel-invalid-kit");
            return;
        }

        UUID challengerId = challenger.getUniqueId();
        UUID targetId = target.getUniqueId();
        long expiresAt = System.currentTimeMillis() + invitationLifetimeMillis;
        invitations.put(targetId, new DuelInvitation(challengerId, targetId, kitId, expiresAt, null, null));
        pendingPlayers.add(challengerId);
        pendingPlayers.add(targetId);
        challenger.sendMessage(plugin.message("duel-challenge-sent")
                .append(Component.text(" " + target.getName() + " (" + kitId + ")", NamedTextColor.GRAY)));
        target.sendMessage(plugin.message("duel-challenge-received")
                .append(Component.text(" " + challenger.getName() + " (" + kitId + ")", NamedTextColor.GRAY)));
    }

    public void accept(Player target) {
        DuelInvitation invitation = invitations.remove(target.getUniqueId());
        if (invitation == null || invitation.expiresAtMillis() <= System.currentTimeMillis()) {
            releasePending(invitation);
            send(target, "duel-invitation-missing");
            return;
        }
        Player challenger = Bukkit.getPlayer(invitation.challengerId());
        if (challenger == null || !challenger.isOnline() || !target.isOnline()) {
            releasePending(invitation);
            send(target, "duel-player-unavailable");
            return;
        }
        if (!pendingPlayers.contains(challenger.getUniqueId())
                || !pendingPlayers.contains(target.getUniqueId())) {
            releasePending(invitation);
            send(target, "duel-busy");
            return;
        }

        reserveAndStart(invitation, challenger, target);
    }

    public void deny(Player target) {
        DuelInvitation invitation = invitations.remove(target.getUniqueId());
        if (invitation == null) {
            send(target, "duel-invitation-missing");
            return;
        }
        releasePending(invitation);
        send(target, "duel-declined");
        notifyOnline(invitation.challengerId(), "duel-declined-by-target");
    }

    public boolean isInMatch(UUID playerId) {
        return matchesByPlayer.containsKey(playerId);
    }

    public boolean isQueued(UUID playerId) {
        return queueByPlayer.containsKey(playerId);
    }

    public void joinQueue(Player player, String rawKitId) {
        UUID playerId = player.getUniqueId();
        if (isBusy(playerId)) {
            send(player, "queue-already-busy");
            return;
        }
        String kitId = rawKitId.trim().toLowerCase(java.util.Locale.ROOT);
        if (!kitService.isCompatible(kitId, "1v1")) {
            send(player, "duel-invalid-kit");
            return;
        }

        Deque<UUID> queue = queuesByKit.computeIfAbsent(kitId, ignored -> new ArrayDeque<>());
        queue.addLast(playerId);
        queueByPlayer.put(playerId, kitId);
        pendingPlayers.add(playerId);
        if (queue.size() < 2) {
            send(player, "queue-joined");
            return;
        }

        UUID firstId = queue.removeFirst();
        UUID secondId = queue.removeFirst();
        queueByPlayer.remove(firstId);
        queueByPlayer.remove(secondId);
        if (queue.isEmpty()) {
            queuesByKit.remove(kitId);
        }
        Player first = Bukkit.getPlayer(firstId);
        Player second = Bukkit.getPlayer(secondId);
        if (first == null || second == null || !first.isOnline() || !second.isOnline()) {
            pendingPlayers.remove(firstId);
            pendingPlayers.remove(secondId);
            notifyOnline(firstId, "duel-player-unavailable");
            notifyOnline(secondId, "duel-player-unavailable");
            return;
        }

        send(first, "queue-found");
        send(second, "queue-found");
        DuelInvitation queueMatch = new DuelInvitation(firstId, secondId, kitId,
                Long.MAX_VALUE, null, null);
        queuePairByPlayer.put(firstId, queueMatch);
        queuePairByPlayer.put(secondId, queueMatch);
        reserveAndStart(queueMatch, first, second);
    }

    public void leaveQueue(Player player) {
        UUID playerId = player.getUniqueId();
        if (removeFromQueue(playerId)) {
            pendingPlayers.remove(playerId);
            send(player, "queue-left");
            return;
        }
        if (cancelQueuePair(playerId, "queue-opponent-cancelled")) {
            send(player, "queue-left");
            return;
        }
        if (!queueByPlayer.containsKey(playerId)) {
            send(player, "queue-not-queued");
        }
    }

    public boolean startTournamentMatch(
            UUID tournamentId,
            UUID tournamentMatchId,
            Player first,
            Player second,
            String rawKitId
    ) {
        String kitId = rawKitId.trim().toLowerCase(java.util.Locale.ROOT);
        if (tournamentId == null || tournamentMatchId == null || first == null || second == null
                || first.equals(second) || !first.isOnline() || !second.isOnline()
                || isBusy(first.getUniqueId()) || isBusy(second.getUniqueId())
                || !kitService.isCompatible(kitId, "1v1")) {
            return false;
        }
        DuelInvitation invitation = new DuelInvitation(
                first.getUniqueId(), second.getUniqueId(), kitId, Long.MAX_VALUE,
                tournamentId, tournamentMatchId);
        pendingPlayers.add(invitation.challengerId());
        pendingPlayers.add(invitation.targetId());
        tournamentPairByPlayer.put(invitation.challengerId(), invitation);
        tournamentPairByPlayer.put(invitation.targetId(), invitation);
        reserveAndStart(invitation, first, second);
        return true;
    }

    public boolean isEnding(UUID playerId) {
        Match match = matchesByPlayer.get(playerId);
        return match != null && match.ending;
    }

    public boolean isMovementAllowed(UUID playerId, Location destination) {
        Match match = matchesByPlayer.get(playerId);
        return match == null || match.initializing || match.ending
                || arenaService.containsLocation(match.lease, destination);
    }

    public boolean canDamage(UUID attackerId, UUID victimId) {
        Match attackerMatch = matchesByPlayer.get(attackerId);
        Match victimMatch = matchesByPlayer.get(victimId);
        return attackerMatch != null && attackerMatch == victimMatch && !attackerMatch.ending
                && !attackerMatch.initializing && attackerMatch.started && !attackerId.equals(victimId);
    }

    public void handlePlayerStateRestored(UUID playerId) {
        Match match = matchesByPlayer.get(playerId);
        if (match == null || !match.finalizing
                || (!match.playerOne.equals(playerId) && !match.playerTwo.equals(playerId))) {
            return;
        }
        match.restoredPlayers.add(playerId);
        completeRecoveryIfPossible(match);
    }

    public void handleDeath(Player defeated) {
        Match match = matchesByPlayer.get(defeated.getUniqueId());
        if (match == null || match.initializing || !match.started || match.finalizing) {
            return;
        }
        match.ending = true;
        match.deathPending = true;
        match.pendingWinnerId = match.otherPlayer(defeated.getUniqueId());
        Player killer = defeated.getKiller();
        match.killCredited = killer != null
                && killer.getUniqueId().equals(match.pendingWinnerId);
    }

    public void handleRespawn(Player player) {
        Match match = matchesByPlayer.get(player.getUniqueId());
        if (match != null && match.started && match.deathPending && !match.finalizing) {
            plugin.getServer().getScheduler().runTaskLater(
                    plugin, () -> finish(match, match.pendingWinnerId), 1L);
        }
    }

    public void handleQuit(Player quitter) {
        UUID quitterId = quitter.getUniqueId();
        DuelInvitation tournamentPair = tournamentPairByPlayer.get(quitterId);
        if (tournamentPair != null) {
            clearTournamentPair(tournamentPair);
            releasePending(tournamentPair);
            notifyTournamentFailure(tournamentPair,
                    new IllegalStateException("Tournament participant disconnected before match start"));
        }
        removeFromQueue(quitterId);
        cancelQueuePair(quitterId, "duel-player-unavailable");
        pendingPlayers.remove(quitterId);
        Match match = matchesByPlayer.get(quitter.getUniqueId());
        if (match != null) {
            if (match.initializing || !match.started) {
                match.abort = true;
            } else if (match.finalizing) {
                onMain(() -> completeRecoveryIfPossible(match));
            } else {
                finish(match, match.otherPlayer(quitter.getUniqueId()));
            }
        }
        DuelInvitation invitation = invitations.remove(quitter.getUniqueId());
        if (invitation != null) {
            releasePending(invitation);
            notifyOnline(invitation.challengerId(), "duel-player-unavailable");
        }
        invitations.values().removeIf(pending -> {
            if (pending.challengerId().equals(quitter.getUniqueId())) {
                releasePending(pending);
                notifyOnline(pending.targetId(), "duel-player-unavailable");
                return true;
            }
            return false;
        });
    }

    public void close() {
        expirationTask.cancel();
        invitations.clear();
        pendingPlayers.clear();
        queuesByKit.clear();
        queueByPlayer.clear();
        queuePairByPlayer.clear();
        tournamentPairByPlayer.clear();
    }

    private void reserveAndStart(DuelInvitation invitation, Player challenger, Player target) {
        arenaService.reserve("1v1", invitation.kitId(), 1, 2)
                .whenComplete((lease, exception) -> onMain(() -> {
                    if (exception != null) {
                        plugin.getLogger().log(Level.SEVERE, "Could not reserve an arena for a duel", exception);
                        releasePending(invitation);
                        clearQueuePair(invitation);
                        clearTournamentPair(invitation);
                        notifyOnline(challenger.getUniqueId(), "duel-start-failed");
                        notifyOnline(target.getUniqueId(), "duel-start-failed");
                        notifyTournamentFailure(invitation, exception);
                        return;
                    }
                    if (lease.isEmpty()) {
                        releasePending(invitation);
                        clearQueuePair(invitation);
                        clearTournamentPair(invitation);
                        notifyOnline(challenger.getUniqueId(), "duel-no-arena");
                        notifyOnline(target.getUniqueId(), "duel-no-arena");
                        notifyTournamentFailure(invitation,
                                new IllegalStateException("No arena is available for the tournament match"));
                        return;
                    }
                    beginReservedDuel(invitation, challenger, target, lease.get());
                }));
    }

    private void beginReservedDuel(
            DuelInvitation invitation,
            Player challenger,
            Player target,
            ArenaService.ArenaLease lease
    ) {
        if (!challenger.isOnline() || !target.isOnline()
                || !pendingPlayers.contains(challenger.getUniqueId())
                || !pendingPlayers.contains(target.getUniqueId())) {
            releasePending(invitation);
            clearQueuePair(invitation);
            clearTournamentPair(invitation);
            resetUnusedReservation(lease);
            notifyTournamentFailure(invitation,
                    new IllegalStateException("Tournament participants became unavailable"));
            return;
        }
        arenaService.markInUse(lease).whenComplete((marked, exception) -> onMain(() -> {
            if (exception != null || !Boolean.TRUE.equals(marked)) {
                if (exception != null) {
                    plugin.getLogger().log(Level.SEVERE, "Could not persist duel arena activation", exception);
                }
                releasePending(invitation);
                clearQueuePair(invitation);
                clearTournamentPair(invitation);
                notifyOnline(challenger.getUniqueId(), "duel-start-failed");
                notifyOnline(target.getUniqueId(), "duel-start-failed");
                notifyTournamentFailure(invitation, exception == null
                        ? new IllegalStateException("Could not activate tournament arena") : exception);
                return;
            }
            if (!pendingPlayers.contains(challenger.getUniqueId())
                    || !pendingPlayers.contains(target.getUniqueId())) {
                releasePending(invitation);
                clearQueuePair(invitation);
                clearTournamentPair(invitation);
                resetUnusedReservation(lease);
                notifyTournamentFailure(invitation,
                        new IllegalStateException("Tournament participants became unavailable"));
                return;
            }

            clearQueuePair(invitation);
            clearTournamentPair(invitation);
            Match match = new Match(lease, challenger.getUniqueId(), challenger.getName(),
                    target.getUniqueId(), target.getName(), invitation.kitId(),
                    invitation.tournamentId(), invitation.tournamentMatchId());
            matchesByPlayer.put(match.playerOne, match);
            matchesByPlayer.put(match.playerTwo, match);
            pendingPlayers.remove(match.playerOne);
            pendingPlayers.remove(match.playerTwo);

            CompletableFuture<Boolean> firstEntry;
            CompletableFuture<Boolean> secondEntry;
            try {
                firstEntry = kitService.enterSession(challenger, match.kitId, "1v1");
                secondEntry = kitService.enterSession(target, match.kitId, "1v1");
            } catch (RuntimeException entryException) {
                plugin.getLogger().log(Level.SEVERE, "Could not initialize duel player state", entryException);
                finish(match, null);
                return;
            }
            CompletableFuture.allOf(firstEntry, secondEntry).whenComplete((ignored, entryException) ->
                    onMain(() -> {
                        match.initializing = false;
                        if (entryException != null || !Boolean.TRUE.equals(firstEntry.getNow(false))
                                || !Boolean.TRUE.equals(secondEntry.getNow(false))
                                || match.abort
                                || !challenger.isOnline() || !target.isOnline()) {
                            if (entryException != null) {
                                plugin.getLogger().log(Level.SEVERE, "Duel player setup failed", entryException);
                            }
                            finish(match, null);
                            return;
                        }
                        Location firstSpawn = arenaService.getSpawnLocation(lease, 1, 0).orElse(null);
                        Location secondSpawn = arenaService.getSpawnLocation(lease, 2, 0).orElse(null);
                        if (firstSpawn == null || secondSpawn == null
                                || !challenger.teleport(firstSpawn) || !target.teleport(secondSpawn)) {
                            finish(match, null);
                            return;
                        }
                        match.started = true;
                        challenger.sendMessage(plugin.message("duel-started"));
                        target.sendMessage(plugin.message("duel-started"));
                    }));
        }));
    }

    private void finish(Match match, UUID winnerId) {
        if (match.finalizing) {
            return;
        }
        match.pendingWinnerId = winnerId;
        match.ending = true;
        match.finalizing = true;
        if (winnerId != null && match.tournamentId == null) {
            UUID loserId = match.otherPlayer(winnerId);
            String winnerName = match.playerName(winnerId);
            String loserName = match.playerName(loserId);
            plugin.getDatabaseService().recordDuelResult(
                            winnerId, winnerName, loserId, loserName, "1v1", match.kitId,
                            match.killCredited)
                    .whenComplete((ignored, exception) -> {
                        if (exception != null) {
                            plugin.getLogger().log(Level.SEVERE, "Could not record duel statistics", exception);
                        }
                    });
            notifyOnline(winnerId, "duel-won");
            notifyOnline(match.otherPlayer(winnerId), "duel-lost");
        } else if (winnerId == null) {
            notifyOnline(match.playerOne, "duel-ended");
            notifyOnline(match.playerTwo, "duel-ended");
        }

        Map<UUID, CompletableFuture<Boolean>> restoreFutures = new HashMap<>();
        for (UUID playerId : Set.of(match.playerOne, match.playerTwo)) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && player.isOnline()) {
                CompletableFuture<Boolean> restoreFuture =
                        kitService.leaveSession(player).thenApply(ignored -> true);
                restoreFutures.put(playerId, restoreFuture);
            }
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
                match.recoveryError = restoreException;
                plugin.getLogger().log(Level.SEVERE,
                        "Could not restore a duel participant; arena remains unavailable",
                        restoreException);
                notifyOnline(match.playerOne, "duel-recovery-required");
                notifyOnline(match.playerTwo, "duel-recovery-required");
                return;
            }
            completeRecoveryIfPossible(match);
        }));
    }

    private void completeRecoveryIfPossible(Match match) {
        if (match.cleanupStarted || !match.finalizing) {
            return;
        }
        for (UUID playerId : Set.of(match.playerOne, match.playerTwo)) {
            if (isOnline(playerId) && !match.restoredPlayers.contains(playerId)) {
                return;
            }
        }
        match.cleanupStarted = true;
        matchesByPlayer.remove(match.playerOne, match);
        matchesByPlayer.remove(match.playerTwo, match);
        arenaService.reset(match.lease).whenComplete((reset, resetException) -> {
            if (resetException != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "Could not reset arena after duel " + match.lease.arenaId(), resetException);
            }
            if (match.tournamentId != null) {
                Throwable tournamentException = match.recoveryError != null
                        ? match.recoveryError : resetException;
                TournamentService tournamentService = plugin.getTournamentService();
                if (tournamentService != null) {
                    onMain(() -> tournamentService.onDuelResolved(
                            match.tournamentId,
                            match.tournamentMatchId,
                            match.recoveryError == null ? match.pendingWinnerId : null,
                            tournamentException
                    ));
                }
            }
        });
    }

    private boolean isOnline(UUID playerId) {
        Player player = Bukkit.getPlayer(playerId);
        return player != null && player.isOnline();
    }

    private void resetUnusedReservation(ArenaService.ArenaLease lease) {
        arenaService.reset(lease).whenComplete((ignored, exception) -> {
            if (exception != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "Could not release unused duel arena " + lease.arenaId(), exception);
            }
        });
    }

    private void expireInvitations() {
        long now = System.currentTimeMillis();
        invitations.values().removeIf(invitation -> {
            if (invitation.expiresAtMillis() > now) {
                return false;
            }
            releasePending(invitation);
            notifyOnline(invitation.challengerId(), "duel-invitation-expired");
            notifyOnline(invitation.targetId(), "duel-invitation-expired");
            return true;
        });
    }

    public boolean isBusy(UUID playerId) {
        FfaService ffaService = plugin.getFfaService();
        if (ffaService != null && ffaService.isInFfa(playerId)) {
            return true;
        }
        TeamDuelService teamDuelService = plugin.getTeamDuelService();
        if (teamDuelService != null && teamDuelService.isBusy(playerId)) {
            return true;
        }
        TeamFfaService teamFfaService = plugin.getTeamFfaService();
        if (teamFfaService != null && teamFfaService.isInTeamFfa(playerId)) {
            return true;
        }
        return pendingPlayers.contains(playerId) || matchesByPlayer.containsKey(playerId)
                || queueByPlayer.containsKey(playerId);
    }

    private boolean removeFromQueue(UUID playerId) {
        String kitId = queueByPlayer.remove(playerId);
        if (kitId == null) {
            return false;
        }
        Deque<UUID> queue = queuesByKit.get(kitId);
        if (queue != null) {
            queue.remove(playerId);
            if (queue.isEmpty()) {
                queuesByKit.remove(kitId);
            }
        }
        return true;
    }

    private boolean cancelQueuePair(UUID playerId, String opponentMessage) {
        DuelInvitation pair = queuePairByPlayer.get(playerId);
        if (pair == null) {
            return false;
        }
        clearQueuePair(pair);
        releasePending(pair);
        notifyOnline(pair.challengerId().equals(playerId) ? pair.targetId() : pair.challengerId(),
                opponentMessage);
        return true;
    }

    private void clearQueuePair(DuelInvitation pair) {
        queuePairByPlayer.remove(pair.challengerId(), pair);
        queuePairByPlayer.remove(pair.targetId(), pair);
    }

    private void clearTournamentPair(DuelInvitation pair) {
        tournamentPairByPlayer.remove(pair.challengerId(), pair);
        tournamentPairByPlayer.remove(pair.targetId(), pair);
    }

    private void notifyTournamentFailure(DuelInvitation invitation, Throwable exception) {
        if (invitation.tournamentId() == null) {
            return;
        }
        TournamentService tournamentService = plugin.getTournamentService();
        if (tournamentService != null) {
            onMain(() -> tournamentService.onDuelResolved(
                    invitation.tournamentId(), invitation.tournamentMatchId(), null, exception));
        }
    }

    private void releasePending(DuelInvitation invitation) {
        if (invitation == null) {
            return;
        }
        pendingPlayers.remove(invitation.challengerId());
        pendingPlayers.remove(invitation.targetId());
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

    private void onMain(Runnable task) {
        try {
            plugin.getServer().getScheduler().runTask(plugin, task);
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not schedule duel operation on server thread", exception);
        }
    }

    private record DuelInvitation(
            UUID challengerId,
            UUID targetId,
            String kitId,
            long expiresAtMillis,
            UUID tournamentId,
            UUID tournamentMatchId
    ) {
    }

    private static final class Match {
        private final ArenaService.ArenaLease lease;
        private final UUID playerOne;
        private final String playerOneName;
        private final UUID playerTwo;
        private final String playerTwoName;
        private final String kitId;
        private final UUID tournamentId;
        private final UUID tournamentMatchId;
        private final Set<UUID> restoredPlayers = new HashSet<>();
        private boolean initializing = true;
        private boolean abort;
        private boolean started;
        private boolean ending;
        private boolean finalizing;
        private boolean cleanupStarted;
        private boolean deathPending;
        private boolean killCredited;
        private UUID pendingWinnerId;
        private Throwable recoveryError;

        private Match(
                ArenaService.ArenaLease lease,
                UUID playerOne,
                String playerOneName,
                UUID playerTwo,
                String playerTwoName,
                String kitId,
                UUID tournamentId,
                UUID tournamentMatchId
        ) {
            this.lease = lease;
            this.playerOne = playerOne;
            this.playerOneName = playerOneName;
            this.playerTwo = playerTwo;
            this.playerTwoName = playerTwoName;
            this.kitId = kitId;
            this.tournamentId = tournamentId;
            this.tournamentMatchId = tournamentMatchId;
        }

        private UUID otherPlayer(UUID playerId) {
            return playerOne.equals(playerId) ? playerTwo : playerOne;
        }

        private String playerName(UUID playerId) {
            return playerOne.equals(playerId) ? playerOneName : playerTwoName;
        }
    }
}

package com.pvp.practice.friend;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.database.DatabaseService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

public final class FriendService {
    private final PracticeTournamentPlugin plugin;
    private final DatabaseService database;
    private final long invitationLifetimeMillis;
    private final Map<UUID, FriendRequest> requestsByTarget = new HashMap<>();
    private final Set<UUID> accepting = new HashSet<>();
    private final BukkitTask expirationTask;

    public FriendService(PracticeTournamentPlugin plugin, DatabaseService database) {
        this.plugin = plugin;
        this.database = database;
        long seconds = plugin.getConfig().getLong("friends.invitation-expiry-seconds", 60L);
        invitationLifetimeMillis = Math.min(3600L, Math.max(5L, seconds)) * 1000L;
        expirationTask = plugin.getServer().getScheduler().runTaskTimer(
                plugin, this::expireRequests, 20L, 20L);
    }

    public void invite(Player requester, Player target) {
        if (requester.equals(target)) {
            send(requester, "friend-self");
            return;
        }
        UUID targetId = target.getUniqueId();
        if (requestsByTarget.containsKey(targetId)) {
            send(requester, "friend-request-already-pending");
            return;
        }
        FriendRequest request = new FriendRequest(
                requester.getUniqueId(),
                requester.getName(),
                targetId,
                target.getName(),
                System.currentTimeMillis() + invitationLifetimeMillis);
        requestsByTarget.put(targetId, request);
        requester.sendMessage(plugin.message("friend-request-sent")
                .append(Component.text(" " + target.getName(), NamedTextColor.GRAY)));
        target.sendMessage(plugin.message("friend-request-received")
                .append(Component.text(" " + requester.getName(), NamedTextColor.GRAY)));
    }

    public void accept(Player target, String requesterName) {
        UUID targetId = target.getUniqueId();
        FriendRequest request = requestsByTarget.get(targetId);
        if (request == null || !request.requesterName().equalsIgnoreCase(requesterName)) {
            send(target, "friend-request-missing");
            return;
        }
        if (request.expiresAtMillis() <= System.currentTimeMillis()) {
            requestsByTarget.remove(targetId, request);
            send(target, "friend-request-expired");
            return;
        }
        if (!accepting.add(targetId)) {
            send(target, "friend-request-processing");
            return;
        }

        database.addFriendship(request.requesterId(), request.requesterName(),
                        request.targetId(), request.targetName())
                .whenComplete((created, exception) -> onMain(() -> {
                    accepting.remove(targetId);
                    if (exception != null) {
                        plugin.getLogger().log(Level.SEVERE, "Could not save friendship for "
                                + request.requesterId() + " and " + targetId, exception);
                        if (request.expiresAtMillis() > System.currentTimeMillis()) {
                            requestsByTarget.putIfAbsent(targetId, request);
                        }
                        send(target, "friend-save-failed");
                        return;
                    }
                    requestsByTarget.remove(targetId, request);
                    FriendRequest reverseRequest = requestsByTarget.get(request.requesterId());
                    if (reverseRequest != null && reverseRequest.requesterId().equals(targetId)) {
                        requestsByTarget.remove(request.requesterId(), reverseRequest);
                    }
                    send(target, Boolean.TRUE.equals(created) ? "friend-added" : "friend-already");
                    notifyOnline(request.requesterId(),
                            Boolean.TRUE.equals(created) ? "friend-request-accepted" : "friend-already");
                }));
    }

    public void decline(Player target, String requesterName) {
        UUID targetId = target.getUniqueId();
        FriendRequest request = requestsByTarget.get(targetId);
        if (request == null || !request.requesterName().equalsIgnoreCase(requesterName)) {
            send(target, "friend-request-missing");
            return;
        }
        requestsByTarget.remove(targetId, request);
        send(target, "friend-request-declined");
        notifyOnline(request.requesterId(), "friend-request-rejected");
    }

    public void remove(Player player, String friendName) {
        database.loadFriends(player.getUniqueId()).whenComplete((friends, exception) -> onMain(() -> {
            if (exception != null) {
                logFailure("Could not load friends for removal", exception);
                send(player, "friend-load-failed");
                return;
            }
            DatabaseService.FriendEntry friend = friends.stream()
                    .filter(entry -> entry.lastKnownName().equalsIgnoreCase(friendName))
                    .findFirst()
                    .orElse(null);
            if (friend == null) {
                send(player, "friend-not-found");
                return;
            }
            database.removeFriendship(player.getUniqueId(), friend.playerId())
                    .whenComplete((removed, removeException) -> onMain(() -> {
                        if (removeException != null) {
                            logFailure("Could not remove friendship with " + friend.playerId(), removeException);
                            send(player, "friend-save-failed");
                        } else if (Boolean.TRUE.equals(removed)) {
                            send(player, "friend-removed");
                            notifyOnline(friend.playerId(), "friend-removed-by-other");
                        } else {
                            send(player, "friend-not-found");
                        }
                    }));
        }));
    }

    public void list(Player player) {
        database.loadFriends(player.getUniqueId()).whenComplete((friends, exception) -> onMain(() -> {
            if (exception != null) {
                logFailure("Could not load friends for " + player.getUniqueId(), exception);
                send(player, "friend-load-failed");
                return;
            }
            if (friends.isEmpty()) {
                send(player, "friends-list-empty");
                return;
            }
            player.sendMessage(plugin.message("friends-list-header"));
            List<DatabaseService.FriendEntry> onlineFirst = friends.stream()
                    .sorted((first, second) -> Boolean.compare(
                            Bukkit.getPlayer(second.playerId()) != null,
                            Bukkit.getPlayer(first.playerId()) != null))
                    .toList();
            for (DatabaseService.FriendEntry friend : onlineFirst) {
                Player online = Bukkit.getPlayer(friend.playerId());
                String name = friend.lastKnownName().isBlank()
                        ? friend.playerId().toString()
                        : friend.lastKnownName();
                player.sendMessage(Component.text("- " + name
                        + (online == null ? " (desconectado)" : " (conectado)"),
                        online == null ? NamedTextColor.GRAY : NamedTextColor.GREEN));
            }
        }));
    }

    public List<String> pendingRequestNames(UUID targetId) {
        FriendRequest request = requestsByTarget.get(targetId);
        if (request == null || request.expiresAtMillis() <= System.currentTimeMillis()) {
            return List.of();
        }
        return List.of(request.requesterName());
    }

    public void handleQuit(Player player) {
        FriendRequest request = requestsByTarget.remove(player.getUniqueId());
        if (request != null) {
            notifyOnline(request.requesterId(), "friend-request-target-left");
        }
    }

    public void close() {
        expirationTask.cancel();
        requestsByTarget.clear();
        accepting.clear();
    }

    private void expireRequests() {
        long now = System.currentTimeMillis();
        requestsByTarget.values().removeIf(request -> {
            if (request.expiresAtMillis() > now) {
                return false;
            }
            notifyOnline(request.requesterId(), "friend-request-expired");
            notifyOnline(request.targetId(), "friend-request-expired");
            return true;
        });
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

    private void onMain(Runnable operation) {
        try {
            plugin.getServer().getScheduler().runTask(plugin, operation);
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not schedule friend operation on server thread", exception);
        }
    }

    private void logFailure(String message, Throwable exception) {
        plugin.getLogger().log(Level.SEVERE, message, exception);
    }

    private record FriendRequest(
            UUID requesterId,
            String requesterName,
            UUID targetId,
            String targetName,
            long expiresAtMillis
    ) {
    }
}

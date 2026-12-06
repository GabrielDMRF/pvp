package com.pvp.practice.party;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.database.DatabaseService;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

public final class PartyService {
    private final PracticeTournamentPlugin plugin;
    private final DatabaseService database;
    private final YamlConfiguration config;
    private final int maximumSize;
    private final long invitationLifetimeMillis;
    private final boolean allowPublicParties;
    private final LeaderDisconnectPolicy leaderDisconnectPolicy;
    private final LegacyComponentSerializer legacy = LegacyComponentSerializer.legacyAmpersand();
    private final Map<UUID, Party> parties = new HashMap<>();
    private final Map<UUID, UUID> partyByMember = new HashMap<>();
    private final Map<UUID, Invitation> invitations = new HashMap<>();
    private final Set<UUID> blockedInvitations = new HashSet<>();
    private final Set<UUID> explicitInvitationPreferences = new HashSet<>();
    private final Set<UUID> preferenceWrites = new HashSet<>();
    private final BukkitTask expirationTask;

    public PartyService(PracticeTournamentPlugin plugin, DatabaseService database) {
        this.plugin = plugin;
        this.database = database;
        File partiesFile = new File(plugin.getDataFolder(), "parties.yml");
        this.config = YamlConfiguration.loadConfiguration(partiesFile);
        try (var reader = new java.io.InputStreamReader(
                plugin.getResource("parties.yml"), java.nio.charset.StandardCharsets.UTF_8)) {
            config.setDefaults(YamlConfiguration.loadConfiguration(reader));
            config.options().copyDefaults(true);
            config.save(partiesFile);
        } catch (java.io.IOException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not merge parties.yml defaults", exception);
        }
        maximumSize = config.getInt("party.maximum-size", 4);
        if (maximumSize < 2 || maximumSize > 100) {
            throw new IllegalArgumentException("parties.yml party.maximum-size must be between 2 and 100");
        }
        long configuredLifetime = config.getLong("party.invite-expiry-seconds", 60);
        invitationLifetimeMillis = Math.min(86_400L, Math.max(5L, configuredLifetime)) * 1000L;
        allowPublicParties = config.getBoolean("party.allow-public-parties", true);
        String policy = config.getString("party.leader-disconnect", "TRANSFER");
        try {
            leaderDisconnectPolicy = LeaderDisconnectPolicy.valueOf(
                    policy == null ? "TRANSFER" : policy.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(
                    "parties.yml party.leader-disconnect must be TRANSFER or DISBAND", exception);
        }
        expirationTask = plugin.getServer().getScheduler().runTaskTimer(
                plugin, this::expireInvitations, 20L, 20L);
    }

    public void create(Player leader) {
        UUID leaderId = leader.getUniqueId();
        if (partyByMember.containsKey(leaderId)) {
            send(leader, "already-in-party");
            return;
        }
        Party party = new Party(UUID.randomUUID(), leaderId, leader.getName());
        parties.put(party.id, party);
        partyByMember.put(leaderId, party.id);
        send(leader, "party-created");
    }

    public void invite(Player leader, Player target) {
        Party party = partyFor(leader);
        if (party == null) {
            send(leader, "not-in-party");
            return;
        }
        if (!party.leader.equals(leader.getUniqueId())) {
            send(leader, "not-leader");
            return;
        }
        if (leader.equals(target)) {
            send(leader, "invite-self");
            return;
        }
        if (party.members.size() >= maximumSize) {
            send(leader, "party-full");
            return;
        }
        if (partyByMember.containsKey(target.getUniqueId())) {
            send(leader, "target-in-party");
            return;
        }
        if (blockedInvitations.contains(target.getUniqueId())) {
            send(leader, "invite-blocked");
            return;
        }

        Invitation oldInvitation = invitations.put(target.getUniqueId(),
                new Invitation(party.id, leader.getUniqueId(), System.currentTimeMillis() + invitationLifetimeMillis));
        if (oldInvitation != null) {
            Party oldParty = parties.get(oldInvitation.partyId());
            if (oldParty != null) {
                Player oldLeader = Bukkit.getPlayer(oldInvitation.leaderId());
                if (oldLeader != null) {
                    send(oldLeader, "invitation-replaced", "target", target.getName());
                }
            }
        }
        send(leader, "party-invite-sent", "target", target.getName());
        send(target, "party-invited", "leader", leader.getName());
    }

    public void accept(Player target) {
        UUID targetId = target.getUniqueId();
        Invitation invitation = invitations.remove(targetId);
        if (invitation == null) {
            send(target, "invitation-missing");
            return;
        }
        if (invitation.expiresAtMillis() <= System.currentTimeMillis()) {
            send(target, "invitation-expired");
            return;
        }
        Party party = parties.get(invitation.partyId());
        if (party == null || !party.leader.equals(invitation.leaderId())
                || partyByMember.containsKey(targetId)) {
            send(target, "invitation-missing");
            return;
        }
        if (party.members.size() >= maximumSize) {
            send(target, "party-full");
            return;
        }

        addMember(party, target);
        send(target, "party-joined");
        broadcast(party, targetId, "member-joined", "target", target.getName());
    }

    public void decline(Player target) {
        Invitation invitation = invitations.remove(target.getUniqueId());
        if (invitation == null) {
            send(target, "invitation-missing");
            return;
        }
        send(target, "invitation-declined");
        Player leader = Bukkit.getPlayer(invitation.leaderId());
        if (leader != null) {
            send(leader, "invitation-declined-by-target", "target", target.getName());
        }
    }

    public void kick(Player leader, String targetName) {
        Party party = partyFor(leader);
        if (!requireLeader(leader, party)) {
            return;
        }
        Player target = findPartyMember(party, targetName);
        if (target == null || target.getUniqueId().equals(party.leader)) {
            send(leader, "member-not-found");
            return;
        }
        removeMember(party, target.getUniqueId());
        send(target, "kicked");
        send(leader, "member-kicked", "target", target.getName());
        broadcast(party, target.getUniqueId(), "member-left", "target", target.getName());
    }

    public void leave(Player member) {
        Party party = partyFor(member);
        if (party == null) {
            send(member, "not-in-party");
            return;
        }
        UUID memberId = member.getUniqueId();
        if (party.leader.equals(memberId)) {
            handleLeaderDeparture(party, memberId, false);
        } else {
            removeMember(party, memberId);
            send(member, "party-left");
            broadcast(party, memberId, "member-left", "target", member.getName());
        }
    }

    public void transfer(Player leader, String targetName) {
        Party party = partyFor(leader);
        if (!requireLeader(leader, party)) {
            return;
        }
        Player target = findPartyMember(party, targetName);
        if (target == null || target.getUniqueId().equals(party.leader)) {
            send(leader, "member-not-found");
            return;
        }
        party.leader = target.getUniqueId();
        send(leader, "leader-transferred", "target", target.getName());
        send(target, "became-leader");
        clearInvitationsForParty(party.id);
    }

    public void disband(Player leader) {
        Party party = partyFor(leader);
        if (!requireLeader(leader, party)) {
            return;
        }
        disband(party, leader.getUniqueId());
    }

    public void setPublic(Player leader, boolean isPublic) {
        Party party = partyFor(leader);
        if (!requireLeader(leader, party)) {
            return;
        }
        if (isPublic && !allowPublicParties) {
            send(leader, "public-disabled");
            return;
        }
        party.isPublic = isPublic;
        send(leader, isPublic ? "party-public" : "party-private");
    }

    public void joinPublic(Player member, Player leader) {
        if (!allowPublicParties) {
            send(member, "public-disabled");
            return;
        }
        if (partyByMember.containsKey(member.getUniqueId())) {
            send(member, "already-in-party");
            return;
        }
        Party party = partyFor(leader);
        if (party == null || !party.leader.equals(leader.getUniqueId()) || !party.isPublic) {
            send(member, "party-not-public");
            return;
        }
        if (party.members.size() >= maximumSize) {
            send(member, "party-full");
            return;
        }
        addMember(party, member);
        send(member, "party-joined");
        broadcast(party, member.getUniqueId(), "member-joined", "target", member.getName());
    }

    public CompletableFuture<Void> setInvitationsEnabled(Player player, boolean enabled) {
        UUID playerId = player.getUniqueId();
        if (preferenceWrites.contains(playerId)) {
            send(player, "invite-preference-saving");
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Party invitation preference is already being saved"));
        }
        boolean previous = isInvitationsEnabled(playerId);
        if (previous == enabled) {
            send(player, enabled ? "invitations-enabled" : "invitations-disabled");
            return CompletableFuture.completedFuture(null);
        }
        if (enabled) {
            blockedInvitations.remove(playerId);
        } else {
            blockedInvitations.add(playerId);
            invitations.remove(playerId);
        }
        explicitInvitationPreferences.add(playerId);
        preferenceWrites.add(playerId);
        CompletableFuture<Void> persisted = database.savePartyInvitationsPreference(
                playerId, player.getName(), enabled);
        persisted.whenComplete((ignored, exception) -> onMain(() -> {
            preferenceWrites.remove(playerId);
            if (exception != null) {
                explicitInvitationPreferences.remove(playerId);
                if (previous) {
                    blockedInvitations.remove(playerId);
                } else {
                    blockedInvitations.add(playerId);
                }
                plugin.getLogger().log(Level.SEVERE,
                        "Could not save party invitation preference for " + playerId, exception);
                if (player.isOnline()) {
                    send(player, "invite-preference-save-failed");
                }
                return;
            }
            explicitInvitationPreferences.remove(playerId);
            if (player.isOnline()) {
                send(player, enabled ? "invitations-enabled" : "invitations-disabled");
            }
        }));
        return persisted;
    }

    public boolean isInvitationsEnabled(UUID playerId) {
        return !blockedInvitations.contains(playerId);
    }

    public void loadPlayerPreferences(Player player) {
        UUID playerId = player.getUniqueId();
        database.loadPartyInvitationsPreference(playerId).whenComplete((enabled, exception) -> onMain(() -> {
            if (exception != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "Could not load party invitation preference for " + playerId, exception);
                return;
            }
            if (!player.isOnline() || explicitInvitationPreferences.contains(playerId)) {
                return;
            }
            if (Boolean.TRUE.equals(enabled)) {
                blockedInvitations.remove(playerId);
            } else {
                blockedInvitations.add(playerId);
            }
        }));
    }

    public void showMembers(Player viewer) {
        Party party = partyFor(viewer);
        if (party == null) {
            send(viewer, "not-in-party");
            return;
        }
        String members = party.members.stream()
                .map(this::displayName)
                .reduce((first, second) -> first + "&7, " + second)
                .orElse("");
        send(viewer, "party-list", "count", Integer.toString(party.members.size()), "members", members);
    }

    public PartyView getParty(UUID memberId) {
        UUID partyId = partyByMember.get(memberId);
        Party party = partyId == null ? null : parties.get(partyId);
        if (party == null) {
            return null;
        }
        return new PartyView(party.id, party.leader, List.copyOf(party.members), party.isPublic);
    }

    public boolean isLeader(UUID memberId) {
        Party party = partyFor(memberId);
        return party != null && party.leader.equals(memberId);
    }

    public int getMaximumSize() {
        return maximumSize;
    }

    public void handleQuit(Player player) {
        UUID playerId = player.getUniqueId();
        invitations.remove(playerId);
        Party party = partyFor(playerId);
        if (party == null) {
            return;
        }
        if (party.leader.equals(playerId)) {
            handleLeaderDeparture(party, playerId, true);
        } else {
            removeMember(party, playerId);
            broadcast(party, playerId, "member-left", "target", player.getName());
        }
    }

    public void close() {
        expirationTask.cancel();
        parties.clear();
        partyByMember.clear();
        invitations.clear();
        blockedInvitations.clear();
        explicitInvitationPreferences.clear();
        preferenceWrites.clear();
    }

    public void sendHelp(Player player) {
        send(player, "help");
    }

    public void sendUnknownSubcommand(Player player) {
        send(player, "unknown-subcommand");
    }

    public void sendTargetNotFound(Player player) {
        send(player, "player-not-found");
    }

    private void handleLeaderDeparture(Party party, UUID departingLeader, boolean disconnected) {
        List<UUID> successors = new ArrayList<>(party.members);
        successors.remove(departingLeader);
        if (leaderDisconnectPolicy == LeaderDisconnectPolicy.DISBAND || successors.isEmpty()) {
            disband(party, departingLeader);
            return;
        }

        UUID successor = successors.stream()
                .filter(id -> Bukkit.getPlayer(id) != null)
                .findFirst()
                .orElse(successors.get(0));
        party.leader = successor;
        removeMember(party, departingLeader);
        clearInvitationsForParty(party.id);
        Player newLeader = Bukkit.getPlayer(successor);
        if (newLeader != null) {
            send(newLeader, "became-leader");
        }
        if (disconnected) {
            broadcast(party, successor, "leader-offline");
        } else {
            send(Bukkit.getPlayer(departingLeader), "party-left");
        }
    }

    private void disband(Party party, UUID departingLeader) {
        parties.remove(party.id);
        for (UUID memberId : party.members) {
            partyByMember.remove(memberId);
            if (!memberId.equals(departingLeader)) {
                Player member = Bukkit.getPlayer(memberId);
                if (member != null) {
                    send(member, "party-disbanded");
                }
            }
        }
        clearInvitationsForParty(party.id);
        Player leader = Bukkit.getPlayer(departingLeader);
        if (leader != null) {
            send(leader, "party-disbanded");
        }
    }

    private void addMember(Party party, Player member) {
        party.members.add(member.getUniqueId());
        party.names.put(member.getUniqueId(), member.getName());
        partyByMember.put(member.getUniqueId(), party.id);
    }

    private void removeMember(Party party, UUID memberId) {
        party.members.remove(memberId);
        party.names.remove(memberId);
        partyByMember.remove(memberId);
        if (party.members.isEmpty()) {
            parties.remove(party.id);
            clearInvitationsForParty(party.id);
        }
    }

    private void expireInvitations() {
        long now = System.currentTimeMillis();
        var iterator = invitations.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Invitation> entry = iterator.next();
            if (entry.getValue().expiresAtMillis() <= now) {
                iterator.remove();
                Player target = Bukkit.getPlayer(entry.getKey());
                if (target != null) {
                    send(target, "invitation-expired");
                }
            }
        }
    }

    private void clearInvitationsForParty(UUID partyId) {
        invitations.entrySet().removeIf(entry -> entry.getValue().partyId().equals(partyId));
    }

    private void broadcast(Party party, UUID excluded, String messageKey, String... replacements) {
        for (UUID memberId : party.members) {
            if (!memberId.equals(excluded)) {
                Player member = Bukkit.getPlayer(memberId);
                if (member != null) {
                    send(member, messageKey, replacements);
                }
            }
        }
    }

    private Player findPartyMember(Party party, String name) {
        if (party == null) {
            return null;
        }
        return party.members.stream()
                .map(Bukkit::getPlayer)
                .filter(player -> player != null && player.getName().equalsIgnoreCase(name))
                .findFirst()
                .orElse(null);
    }

    private String displayName(UUID memberId) {
        Party party = partyFor(memberId);
        String name = party == null ? null : party.names.get(memberId);
        return name == null ? memberId.toString() : name;
    }

    private Party partyFor(Player player) {
        return partyFor(player.getUniqueId());
    }

    private Party partyFor(UUID memberId) {
        UUID partyId = partyByMember.get(memberId);
        return partyId == null ? null : parties.get(partyId);
    }

    private boolean requireLeader(Player player, Party party) {
        if (party == null) {
            send(player, "not-in-party");
            return false;
        }
        if (!party.leader.equals(player.getUniqueId())) {
            send(player, "not-leader");
            return false;
        }
        return true;
    }

    private void send(Player player, String key, String... replacements) {
        if (player == null) {
            return;
        }
        String prefix = messageText("prefix", "");
        String message = messageText(key, key);
        if (replacements.length % 2 != 0) {
            throw new IllegalArgumentException("Message replacements must be key/value pairs");
        }
        for (int i = 0; i < replacements.length; i += 2) {
            message = message.replace("%" + replacements[i] + "%", replacements[i + 1]);
        }
        player.sendMessage(legacy.deserialize(prefix + message));
    }

    private void onMain(Runnable operation) {
        try {
            plugin.getServer().getScheduler().runTask(plugin, operation);
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE,
                    "Could not schedule party preference update on server thread", exception);
        }
    }

    private String messageText(String key, String fallback) {
        String value = config.getString("messages." + key);
        if (value == null) {
            plugin.getLogger().warning("Missing parties.yml message: messages." + key);
            return fallback;
        }
        return value;
    }

    private enum LeaderDisconnectPolicy {
        TRANSFER,
        DISBAND
    }

    private static final class Party {
        private final UUID id;
        private UUID leader;
        private final LinkedHashSet<UUID> members = new LinkedHashSet<>();
        private final Map<UUID, String> names = new HashMap<>();
        private boolean isPublic;

        private Party(UUID id, UUID leader, String leaderName) {
            this.id = id;
            this.leader = leader;
            this.members.add(leader);
            this.names.put(leader, leaderName);
        }
    }

    private record Invitation(UUID partyId, UUID leaderId, long expiresAtMillis) {
    }

    public record PartyView(UUID id, UUID leaderId, List<UUID> members, boolean isPublic) {
    }
}

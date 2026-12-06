package com.pvp.practice.tournament;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.database.DatabaseService;
import com.pvp.practice.match.DuelService;
import com.pvp.practice.kit.KitService;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.logging.Level;

public final class TournamentService {
    private static final int MAX_PARTICIPANTS = 32;
    private static final int SNAPSHOT_VERSION = 1;
    private final PracticeTournamentPlugin plugin;
    private final KitService kitService;
    private final DuelService duelService;
    private final Map<UUID, Tournament> tournamentsById = new HashMap<>();
    private final Map<String, UUID> tournamentsByName = new HashMap<>();
    private final Map<UUID, UUID> tournamentByParticipant = new HashMap<>();
    private boolean loaded;
    private boolean loadFailed;

    public TournamentService(
            PracticeTournamentPlugin plugin,
            KitService kitService,
            DuelService duelService
    ) {
        this.plugin = plugin;
        this.kitService = kitService;
        this.duelService = duelService;
    }

    public void load() {
        plugin.getDatabaseService().loadTournaments().whenComplete((records, exception) -> onMain(() -> {
            if (exception != null) {
                loadFailed = true;
                plugin.getLogger().log(Level.SEVERE, "Could not load persisted tournaments", exception);
                return;
            }
            for (DatabaseService.TournamentRecord record : records) {
                try {
                    Tournament tournament = decode(record);
                    tournamentsById.put(tournament.id, tournament);
                    tournamentsByName.put(normalizeName(tournament.name), tournament.id);
                    registerActiveParticipants(tournament);
                    if (tournament.status == TournamentStatus.PAUSED) {
                        persist(tournament, (saved, saveException) -> {
                            if (!saved) {
                                plugin.getLogger().log(Level.SEVERE,
                                        "Could not persist recovered tournament " + tournament.id, saveException);
                            }
                        });
                    }
                } catch (IOException | IllegalArgumentException decodeException) {
                    plugin.getLogger().log(Level.SEVERE,
                            "Ignoring invalid tournament record " + record.tournamentId(), decodeException);
                }
            }
            loaded = true;
        }));
    }

    public void create(CommandSender sender, String rawName, String rawKitId) {
        if (!requireLoaded(sender)) {
            return;
        }
        String name = normalizeName(rawName);
        String kitId = rawKitId.trim().toLowerCase(Locale.ROOT);
        if (!name.matches("[a-z0-9][a-z0-9_-]{0,23}")) {
            send(sender, "tournament-invalid-name");
            return;
        }
        if (!kitService.isCompatible(kitId, "1v1")) {
            send(sender, "tournament-invalid-kit");
            return;
        }
        if (tournamentsByName.containsKey(name)) {
            send(sender, "tournament-exists");
            return;
        }
        long now = System.currentTimeMillis();
        Tournament tournament = new Tournament(UUID.randomUUID(), name, kitId, now);
        tournamentsById.put(tournament.id, tournament);
        tournamentsByName.put(name, tournament.id);
        persist(tournament, (saved, exception) -> {
            if (!saved) {
                tournamentsById.remove(tournament.id);
                tournamentsByName.remove(name, tournament.id);
                logSaveFailure(tournament, exception);
                send(sender, "tournament-save-failed");
                return;
            }
            sender.sendMessage(plugin.message("tournament-created")
                    .append(Component.text(" " + tournament.name)));
        });
    }

    public void join(Player player, String rawName) {
        if (!requireLoaded(player)) {
            return;
        }
        Tournament tournament = find(rawName);
        if (tournament == null) {
            send(player, "tournament-not-found");
            return;
        }
        if (tournament.persisting) {
            send(player, "tournament-saving");
            return;
        }
        if (tournament.status != TournamentStatus.OPEN) {
            send(player, "tournament-not-open");
            return;
        }
        UUID playerId = player.getUniqueId();
        if (tournament.participants.containsKey(playerId)) {
            send(player, "tournament-already-joined");
            return;
        }
        if (tournamentByParticipant.containsKey(playerId) || duelService.isBusy(playerId)) {
            send(player, "tournament-busy");
            return;
        }
        if (tournament.participants.size() >= MAX_PARTICIPANTS) {
            send(player, "tournament-full");
            return;
        }
        Participant participant = new Participant(
                playerId, player.getName(), tournament.participants.size() + 1,
                ParticipantStatus.REGISTERED);
        tournament.participants.put(playerId, participant);
        tournamentByParticipant.put(playerId, tournament.id);
        persist(tournament, (saved, exception) -> {
            if (!saved) {
                tournament.participants.remove(playerId, participant);
                tournamentByParticipant.remove(playerId, tournament.id);
                logSaveFailure(tournament, exception);
                send(player, "tournament-save-failed");
                return;
            }
            send(player, "tournament-joined");
            broadcast(tournament, "tournament-participant-joined", player.getName());
        });
    }

    public void leave(Player player, String rawName) {
        if (!requireLoaded(player)) {
            return;
        }
        Tournament tournament = find(rawName);
        if (tournament == null) {
            send(player, "tournament-not-found");
            return;
        }
        if (tournament.persisting) {
            send(player, "tournament-saving");
            return;
        }
        if (tournament.status != TournamentStatus.OPEN) {
            send(player, "tournament-not-open");
            return;
        }
        UUID playerId = player.getUniqueId();
        Participant participant = tournament.participants.remove(playerId);
        if (participant == null) {
            send(player, "tournament-not-registered");
            return;
        }
        tournamentByParticipant.remove(playerId, tournament.id);
        persist(tournament, (saved, exception) -> {
            if (!saved) {
                tournament.participants.put(playerId, participant);
                tournamentByParticipant.put(playerId, tournament.id);
                logSaveFailure(tournament, exception);
                send(player, "tournament-save-failed");
                return;
            }
            send(player, "tournament-left");
        });
    }

    public void start(CommandSender sender, String rawName) {
        if (!requireLoaded(sender)) {
            return;
        }
        Tournament tournament = find(rawName);
        if (tournament == null) {
            send(sender, "tournament-not-found");
            return;
        }
        if (tournament.persisting) {
            send(sender, "tournament-saving");
            return;
        }
        if (tournament.status != TournamentStatus.OPEN) {
            send(sender, "tournament-not-open");
            return;
        }
        if (tournamentsById.values().stream().anyMatch(other -> other != tournament
                && other.status == TournamentStatus.RUNNING)) {
            send(sender, "tournament-active-exists");
            return;
        }
        if (tournament.participants.size() < 2) {
            send(sender, "tournament-minimum");
            return;
        }
        if (tournament.participants.keySet().stream().anyMatch(playerId -> {
            Player player = Bukkit.getPlayer(playerId);
            return player == null || !player.isOnline();
        })) {
            send(sender, "tournament-online-required");
            return;
        }

        List<UUID> seededPlayers = new ArrayList<>(tournament.participants.keySet());
        Collections.shuffle(seededPlayers);
        for (int index = 0; index < seededPlayers.size(); index++) {
            Participant participant = tournament.participants.get(seededPlayers.get(index));
            participant.seed = index + 1;
            participant.status = ParticipantStatus.IN_BRACKET;
        }
        tournament.rounds.clear();
        tournament.currentRound = 0;
        tournament.rounds.add(createRound(seededPlayers));
        tournament.status = TournamentStatus.RUNNING;
        persist(tournament, (saved, exception) -> {
            if (!saved) {
                tournament.status = TournamentStatus.OPEN;
                tournament.rounds.clear();
                tournament.currentRound = 0;
                for (Participant participant : tournament.participants.values()) {
                    participant.status = ParticipantStatus.REGISTERED;
                }
                logSaveFailure(tournament, exception);
                send(sender, "tournament-save-failed");
                return;
            }
            sender.sendMessage(plugin.message("tournament-started")
                    .append(Component.text(" " + tournament.name)));
            broadcast(tournament, "tournament-started", "");
            advance(tournament);
        });
    }

    public void resume(CommandSender sender, String rawName) {
        if (!requireLoaded(sender)) {
            return;
        }
        Tournament tournament = find(rawName);
        if (tournament == null) {
            send(sender, "tournament-not-found");
            return;
        }
        if (tournament.persisting) {
            send(sender, "tournament-saving");
            return;
        }
        if (tournament.status != TournamentStatus.PAUSED) {
            send(sender, "tournament-not-paused");
            return;
        }
        if (tournamentsById.values().stream().anyMatch(other -> other != tournament
                && other.status == TournamentStatus.RUNNING)) {
            send(sender, "tournament-active-exists");
            return;
        }
        tournament.status = TournamentStatus.RUNNING;
        persist(tournament, (saved, exception) -> {
            if (!saved) {
                tournament.status = TournamentStatus.PAUSED;
                logSaveFailure(tournament, exception);
                send(sender, "tournament-save-failed");
                return;
            }
            send(sender, "tournament-resumed");
            advance(tournament);
        });
    }

    public void cancel(CommandSender sender, String rawName) {
        if (!requireLoaded(sender)) {
            return;
        }
        Tournament tournament = find(rawName);
        if (tournament == null) {
            send(sender, "tournament-not-found");
            return;
        }
        if (tournament.persisting) {
            send(sender, "tournament-saving");
            return;
        }
        if (tournament.status == TournamentStatus.COMPLETED
                || tournament.status == TournamentStatus.CANCELLED
                || hasActiveMatch(tournament)) {
            send(sender, "tournament-cannot-cancel");
            return;
        }
        TournamentStatus previousStatus = tournament.status;
        tournament.status = TournamentStatus.CANCELLED;
        clearRegistrations(tournament);
        persist(tournament, (saved, exception) -> {
            if (!saved) {
                tournament.status = previousStatus;
                registerActiveParticipants(tournament);
                logSaveFailure(tournament, exception);
                send(sender, "tournament-save-failed");
                return;
            }
            send(sender, "tournament-cancelled");
            broadcast(tournament, "tournament-cancelled", "");
        });
    }

    public void showStatus(CommandSender sender, String rawName) {
        if (!requireLoaded(sender)) {
            return;
        }
        Tournament tournament = find(rawName);
        if (tournament == null) {
            send(sender, "tournament-not-found");
            return;
        }
        sender.sendMessage(plugin.message("tournament-status")
                .append(Component.text(" " + tournament.name + " - "
                        + tournament.status.name().toLowerCase(Locale.ROOT)
                        + ", kit: " + tournament.kitId
                        + ", inscritos: " + tournament.participants.size())));
    }

    public void showBracket(CommandSender sender, String rawName) {
        if (!requireLoaded(sender)) {
            return;
        }
        Tournament tournament = find(rawName);
        if (tournament == null) {
            send(sender, "tournament-not-found");
            return;
        }
        if (tournament.rounds.isEmpty()) {
            send(sender, "tournament-bracket-not-started");
            return;
        }
        sender.sendMessage(plugin.message("tournament-bracket-header")
                .append(Component.text(" " + tournament.name)));
        for (int roundIndex = 0; roundIndex < tournament.rounds.size(); roundIndex++) {
            sender.sendMessage(Component.text("Ronda " + (roundIndex + 1) + ":"));
            for (BracketMatch match : tournament.rounds.get(roundIndex).matches) {
                String second = match.playerTwo == null ? "Pase" : playerName(tournament, match.playerTwo);
                String result = match.winnerId == null
                        ? match.status.name().toLowerCase(Locale.ROOT)
                        : "ganador: " + playerName(tournament, match.winnerId);
                sender.sendMessage(Component.text("- " + playerName(tournament, match.playerOne)
                        + " vs " + second + " (" + result + ")"));
            }
        }
    }

    public List<String> getTournamentNames() {
        return tournamentsByName.keySet().stream().sorted().toList();
    }

    public boolean isLoaded() {
        return loaded && !loadFailed;
    }

    public List<TournamentAdminView> getAdminSnapshot() {
        if (!isLoaded()) {
            return List.of();
        }
        return tournamentsById.values().stream()
                .map(tournament -> new TournamentAdminView(
                        tournament.id.toString(),
                        tournament.name,
                        tournament.kitId,
                        tournament.status.name().toLowerCase(Locale.ROOT),
                        tournament.participants.values().stream()
                                .sorted(java.util.Comparator.comparingInt(participant -> participant.seed))
                                .map(participant -> new TournamentParticipantView(
                                        participant.playerId.toString(),
                                        participant.playerName,
                                        participant.seed,
                                        participant.status.name().toLowerCase(Locale.ROOT)))
                                .toList(),
                        tournament.rounds.stream()
                                .map(round -> new TournamentRoundView(round.matches.stream()
                                        .map(match -> new TournamentMatchView(
                                                match.id.toString(),
                                                playerName(tournament, match.playerOne),
                                                match.playerTwo == null
                                                        ? null : playerName(tournament, match.playerTwo),
                                                match.winnerId == null
                                                        ? null : playerName(tournament, match.winnerId),
                                                match.status.name().toLowerCase(Locale.ROOT)))
                                        .toList()))
                                .toList()
                ))
                .sorted((first, second) -> first.name().compareTo(second.name()))
                .toList();
    }

    public void onDuelResolved(
            UUID tournamentId,
            UUID matchId,
            UUID winnerId,
            Throwable exception
    ) {
        Tournament tournament = tournamentsById.get(tournamentId);
        if (tournament == null || tournament.status != TournamentStatus.RUNNING) {
            return;
        }
        if (tournament.persisting) {
            plugin.getLogger().severe("Received a tournament duel result while tournament "
                    + tournament.name + " was already being persisted");
            return;
        }
        BracketMatch match = findMatch(tournament, matchId);
        if (match == null || match.status != MatchStatus.ACTIVE) {
            return;
        }
        if (exception != null || winnerId == null
                || (!winnerId.equals(match.playerOne) && !winnerId.equals(match.playerTwo))) {
            match.status = MatchStatus.PENDING;
            tournament.status = TournamentStatus.PAUSED;
            if (exception != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "Tournament duel failed for tournament " + tournament.name, exception);
            }
            persist(tournament, (saved, saveException) -> {
                if (!saved) {
                    logSaveFailure(tournament, saveException);
                }
                broadcast(tournament, "tournament-paused", "");
            });
            return;
        }

        match.winnerId = winnerId;
        match.status = MatchStatus.DONE;
        UUID loserId = winnerId.equals(match.playerOne) ? match.playerTwo : match.playerOne;
        Participant winner = tournament.participants.get(winnerId);
        Participant loser = tournament.participants.get(loserId);
        if (winner != null) {
            winner.status = ParticipantStatus.IN_BRACKET;
        }
        if (loser != null) {
            loser.status = ParticipantStatus.ELIMINATED;
        }
        persist(tournament, (saved, saveException) -> {
            if (!saved) {
                tournament.status = TournamentStatus.PAUSED;
                logSaveFailure(tournament, saveException);
                broadcast(tournament, "tournament-paused", "");
                return;
            }
            notifyOnline(winnerId, "tournament-match-won");
            notifyOnline(loserId, "tournament-match-lost");
            advance(tournament);
        });
    }

    public void close() {
        loaded = false;
    }

    private void advance(Tournament tournament) {
        if (tournament.status != TournamentStatus.RUNNING || tournament.rounds.isEmpty()) {
            return;
        }
        if (tournament.currentRound < 0 || tournament.currentRound >= tournament.rounds.size()) {
            pause(tournament, null);
            return;
        }
        Round round = tournament.rounds.get(tournament.currentRound);
        BracketMatch nextMatch = round.matches.stream()
                .filter(match -> match.status == MatchStatus.PENDING)
                .findFirst()
                .orElse(null);
        if (nextMatch != null) {
            startMatch(tournament, nextMatch);
            return;
        }
        if (round.matches.stream().anyMatch(match -> match.status == MatchStatus.ACTIVE)) {
            return;
        }
        if (round.matches.stream().anyMatch(match -> match.status != MatchStatus.DONE)) {
            pause(tournament, null);
            return;
        }
        List<UUID> winners = round.matches.stream().map(match -> match.winnerId).toList();
        if (winners.size() == 1) {
            complete(tournament, winners.get(0));
            return;
        }
        tournament.rounds.add(createRound(winners));
        tournament.currentRound++;
        persist(tournament, (saved, exception) -> {
            if (!saved) {
                tournament.currentRound--;
                tournament.rounds.remove(tournament.rounds.size() - 1);
                tournament.status = TournamentStatus.PAUSED;
                logSaveFailure(tournament, exception);
                broadcast(tournament, "tournament-paused", "");
                return;
            }
            advance(tournament);
        });
    }

    private void startMatch(Tournament tournament, BracketMatch match) {
        Player first = Bukkit.getPlayer(match.playerOne);
        Player second = match.playerTwo == null ? null : Bukkit.getPlayer(match.playerTwo);
        if (first == null || second == null || !first.isOnline() || !second.isOnline()) {
            pause(tournament, null);
            return;
        }
        match.status = MatchStatus.ACTIVE;
        persist(tournament, (saved, exception) -> {
            if (!saved) {
                match.status = MatchStatus.PENDING;
                tournament.status = TournamentStatus.PAUSED;
                logSaveFailure(tournament, exception);
                broadcast(tournament, "tournament-paused", "");
                return;
            }
            boolean accepted = duelService.startTournamentMatch(
                    tournament.id, match.id, first, second, tournament.kitId);
            if (!accepted) {
                match.status = MatchStatus.PENDING;
                tournament.status = TournamentStatus.PAUSED;
                persist(tournament, (savedAgain, saveException) -> {
                    if (!savedAgain) {
                        logSaveFailure(tournament, saveException);
                    }
                    broadcast(tournament, "tournament-paused", "");
                });
                return;
            }
            notifyOnline(match.playerOne, "tournament-match-started");
            if (match.playerTwo != null) {
                notifyOnline(match.playerTwo, "tournament-match-started");
            }
        });
    }

    private void complete(Tournament tournament, UUID winnerId) {
        tournament.status = TournamentStatus.COMPLETED;
        Participant champion = tournament.participants.get(winnerId);
        if (champion != null) {
            champion.status = ParticipantStatus.CHAMPION;
        }
        clearRegistrations(tournament);
        persist(tournament, (saved, exception) -> {
            if (!saved) {
                tournament.status = TournamentStatus.PAUSED;
                if (champion != null) {
                    champion.status = ParticipantStatus.IN_BRACKET;
                }
                registerActiveParticipants(tournament);
                logSaveFailure(tournament, exception);
                broadcast(tournament, "tournament-paused", "");
                return;
            }
            notifyOnline(winnerId, "tournament-champion");
            broadcast(tournament, "tournament-completed", playerName(tournament, winnerId));
        });
    }

    private void pause(Tournament tournament, Throwable exception) {
        tournament.status = TournamentStatus.PAUSED;
        persist(tournament, (saved, saveException) -> {
            if (!saved) {
                logSaveFailure(tournament, saveException);
            }
            if (exception != null) {
                plugin.getLogger().log(Level.SEVERE, "Tournament " + tournament.name + " paused", exception);
            }
            broadcast(tournament, "tournament-paused", "");
        });
    }

    private Round createRound(List<UUID> advancingPlayers) {
        Round round = new Round();
        for (int index = 0; index < advancingPlayers.size(); index += 2) {
            UUID first = advancingPlayers.get(index);
            UUID second = index + 1 < advancingPlayers.size() ? advancingPlayers.get(index + 1) : null;
            BracketMatch match = new BracketMatch(UUID.randomUUID(), first, second);
            if (second == null) {
                match.winnerId = first;
                match.status = MatchStatus.DONE;
            }
            round.matches.add(match);
        }
        return round;
    }

    private void persist(Tournament tournament, BiConsumer<Boolean, Throwable> completion) {
        if (tournament.persisting) {
            completion.accept(false, new IllegalStateException(
                    "Tournament persistence is already in progress: " + tournament.id));
            return;
        }
        tournament.persisting = true;
        byte[] blob;
        try {
            blob = encode(tournament);
        } catch (IOException exception) {
            tournament.persisting = false;
            completion.accept(false, exception);
            return;
        }
        List<DatabaseService.TournamentParticipantRecord> participants =
                tournament.participants.values().stream()
                        .map(participant -> new DatabaseService.TournamentParticipantRecord(
                                participant.playerId, participant.seed, participant.status.name()))
                        .toList();
        tournament.updatedAt = System.currentTimeMillis();
        DatabaseService.TournamentRecord record = new DatabaseService.TournamentRecord(
                tournament.id,
                tournament.name,
                tournament.status.name(),
                blob,
                tournament.createdAt,
                tournament.updatedAt,
                participants
        );
        plugin.getDatabaseService().saveTournament(record).whenComplete((ignored, exception) ->
                onMain(() -> {
                    tournament.persisting = false;
                    completion.accept(exception == null, exception);
                }));
    }

    private byte[] encode(Tournament tournament) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeInt(SNAPSHOT_VERSION);
            output.writeUTF(tournament.kitId);
            output.writeInt(tournament.currentRound);
            output.writeInt(tournament.participants.size());
            for (Participant participant : tournament.participants.values()) {
                output.writeUTF(participant.playerId.toString());
                output.writeUTF(participant.playerName);
            }
            output.writeInt(tournament.rounds.size());
            for (Round round : tournament.rounds) {
                output.writeInt(round.matches.size());
                for (BracketMatch match : round.matches) {
                    output.writeUTF(match.id.toString());
                    output.writeUTF(match.playerOne.toString());
                    writeNullableUuid(output, match.playerTwo);
                    writeNullableUuid(output, match.winnerId);
                    output.writeUTF(match.status.name());
                }
            }
        }
        return bytes.toByteArray();
    }

    private Tournament decode(DatabaseService.TournamentRecord record) throws IOException {
        String kitId;
        int currentRound;
        Map<UUID, String> participantNames = new HashMap<>();
        List<Round> rounds = new ArrayList<>();
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(record.configBlob()))) {
            if (input.readInt() != SNAPSHOT_VERSION) {
                throw new IOException("Unsupported tournament snapshot version");
            }
            kitId = input.readUTF();
            if (!kitService.isCompatible(kitId, "1v1")) {
                throw new IOException("Tournament kit is no longer compatible with 1v1");
            }
            currentRound = input.readInt();
            int nameCount = checkedCount(input.readInt(), MAX_PARTICIPANTS, "participant");
            for (int index = 0; index < nameCount; index++) {
                participantNames.put(UUID.fromString(input.readUTF()), input.readUTF());
            }
            int roundCount = checkedCount(input.readInt(), 6, "round");
            for (int roundIndex = 0; roundIndex < roundCount; roundIndex++) {
                Round round = new Round();
                int matchCount = checkedCount(input.readInt(), MAX_PARTICIPANTS, "match");
                for (int matchIndex = 0; matchIndex < matchCount; matchIndex++) {
                    UUID matchId = UUID.fromString(input.readUTF());
                    UUID first = UUID.fromString(input.readUTF());
                    UUID second = readNullableUuid(input);
                    UUID winner = readNullableUuid(input);
                    MatchStatus status = MatchStatus.valueOf(input.readUTF());
                    if (status == MatchStatus.ACTIVE) {
                        status = MatchStatus.PENDING;
                    }
                    round.matches.add(new BracketMatch(matchId, first, second, winner, status));
                }
                rounds.add(round);
            }
            if (input.available() != 0) {
                throw new IOException("Tournament snapshot contains trailing bytes");
            }
        } catch (IllegalArgumentException exception) {
            throw new IOException("Tournament snapshot contains invalid data", exception);
        }
        if (record.participants().size() > MAX_PARTICIPANTS
                || currentRound < 0 || (rounds.isEmpty() ? currentRound != 0 : currentRound >= rounds.size())) {
            throw new IOException("Tournament snapshot has invalid limits");
        }
        TournamentStatus status;
        try {
            status = TournamentStatus.valueOf(record.status().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Tournament status is invalid", exception);
        }
        if (status == TournamentStatus.RUNNING) {
            status = TournamentStatus.PAUSED;
        }
        Tournament tournament = new Tournament(
                record.tournamentId(), record.name(), kitId, record.createdAt());
        tournament.updatedAt = record.updatedAt();
        tournament.status = status;
        tournament.currentRound = currentRound;
        tournament.rounds.addAll(rounds);
        for (DatabaseService.TournamentParticipantRecord participantRecord : record.participants()) {
            UUID playerId = participantRecord.playerId();
            ParticipantStatus participantStatus = ParticipantStatus.valueOf(participantRecord.status());
            String playerName = participantNames.getOrDefault(playerId, playerId.toString());
            tournament.participants.put(playerId, new Participant(
                    playerId, playerName, participantRecord.seed(), participantStatus));
        }
        if (participantNames.size() != tournament.participants.size()
                || !tournament.participants.keySet().containsAll(participantNames.keySet())) {
            throw new IOException("Tournament participant snapshot does not match persisted participants");
        }
        return tournament;
    }

    private int checkedCount(int count, int maximum, String field) throws IOException {
        if (count < 0 || count > maximum) {
            throw new IOException("Invalid " + field + " count in tournament snapshot");
        }
        return count;
    }

    private void writeNullableUuid(DataOutputStream output, UUID value) throws IOException {
        output.writeBoolean(value != null);
        if (value != null) {
            output.writeUTF(value.toString());
        }
    }

    private UUID readNullableUuid(DataInputStream input) throws IOException {
        return input.readBoolean() ? UUID.fromString(input.readUTF()) : null;
    }

    private BracketMatch findMatch(Tournament tournament, UUID matchId) {
        for (Round round : tournament.rounds) {
            for (BracketMatch match : round.matches) {
                if (match.id.equals(matchId)) {
                    return match;
                }
            }
        }
        return null;
    }

    private Tournament find(String rawName) {
        UUID id = tournamentsByName.get(normalizeName(rawName));
        return id == null ? null : tournamentsById.get(id);
    }

    private String normalizeName(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    private String playerName(Tournament tournament, UUID playerId) {
        Participant participant = tournament.participants.get(playerId);
        return participant == null ? playerId.toString() : participant.playerName;
    }

    private void registerActiveParticipants(Tournament tournament) {
        if (tournament.status != TournamentStatus.OPEN
                && tournament.status != TournamentStatus.RUNNING
                && tournament.status != TournamentStatus.PAUSED) {
            return;
        }
        for (Participant participant : tournament.participants.values()) {
            if (participant.status != ParticipantStatus.ELIMINATED
                    && participant.status != ParticipantStatus.CHAMPION) {
                tournamentByParticipant.put(participant.playerId, tournament.id);
            }
        }
    }

    private void clearRegistrations(Tournament tournament) {
        for (UUID participantId : tournament.participants.keySet()) {
            tournamentByParticipant.remove(participantId, tournament.id);
        }
    }

    private boolean hasActiveMatch(Tournament tournament) {
        return tournament.rounds.stream()
                .flatMap(round -> round.matches.stream())
                .anyMatch(match -> match.status == MatchStatus.ACTIVE);
    }

    private void broadcast(Tournament tournament, String messageKey, String detail) {
        for (Participant participant : tournament.participants.values()) {
            Player player = Bukkit.getPlayer(participant.playerId);
            if (player != null && player.isOnline()) {
                Component message = plugin.message(messageKey);
                if (!detail.isBlank()) {
                    message = message.append(Component.text(" " + detail));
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

    private boolean requireLoaded(CommandSender sender) {
        if (!loaded || loadFailed) {
            send(sender, loadFailed ? "tournament-load-failed" : "tournament-loading");
            return false;
        }
        return true;
    }

    private void send(CommandSender sender, String messageKey) {
        sender.sendMessage(plugin.message(messageKey));
    }

    private void logSaveFailure(Tournament tournament, Throwable exception) {
        if (exception != null) {
            plugin.getLogger().log(Level.SEVERE,
                    "Could not persist tournament " + tournament.name, exception);
        }
    }

    private void onMain(Runnable operation) {
        try {
            if (Bukkit.isPrimaryThread()) {
                operation.run();
            } else {
                Bukkit.getScheduler().runTask(plugin, operation);
            }
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not schedule tournament operation", exception);
        }
    }

    private enum TournamentStatus {
        OPEN,
        RUNNING,
        PAUSED,
        COMPLETED,
        CANCELLED
    }

    private enum ParticipantStatus {
        REGISTERED,
        IN_BRACKET,
        ELIMINATED,
        CHAMPION
    }

    private enum MatchStatus {
        PENDING,
        ACTIVE,
        DONE
    }

    private static final class Tournament {
        private final UUID id;
        private final String name;
        private final String kitId;
        private final long createdAt;
        private final Map<UUID, Participant> participants = new HashMap<>();
        private final List<Round> rounds = new ArrayList<>();
        private TournamentStatus status = TournamentStatus.OPEN;
        private boolean persisting;
        private int currentRound;
        private long updatedAt;

        private Tournament(UUID id, String name, String kitId, long createdAt) {
            this.id = id;
            this.name = name;
            this.kitId = kitId;
            this.createdAt = createdAt;
            updatedAt = createdAt;
        }
    }

    private static final class Participant {
        private final UUID playerId;
        private final String playerName;
        private int seed;
        private ParticipantStatus status;

        private Participant(UUID playerId, String playerName, int seed, ParticipantStatus status) {
            this.playerId = playerId;
            this.playerName = playerName;
            this.seed = seed;
            this.status = status;
        }
    }

    private static final class Round {
        private final List<BracketMatch> matches = new ArrayList<>();
    }

    private static final class BracketMatch {
        private final UUID id;
        private final UUID playerOne;
        private final UUID playerTwo;
        private UUID winnerId;
        private MatchStatus status = MatchStatus.PENDING;

        private BracketMatch(UUID id, UUID playerOne, UUID playerTwo) {
            this(id, playerOne, playerTwo, null, MatchStatus.PENDING);
        }

        private BracketMatch(
                UUID id,
                UUID playerOne,
                UUID playerTwo,
                UUID winnerId,
                MatchStatus status
        ) {
            this.id = id;
            this.playerOne = playerOne;
            this.playerTwo = playerTwo;
            this.winnerId = winnerId;
            this.status = status;
        }
    }

    public record TournamentAdminView(
            String id,
            String name,
            String kit,
            String status,
            List<TournamentParticipantView> participants,
            List<TournamentRoundView> rounds
    ) {
        public TournamentAdminView {
            participants = List.copyOf(participants);
            rounds = List.copyOf(rounds);
        }
    }

    public record TournamentParticipantView(String id, String name, int seed, String status) {
    }

    public record TournamentRoundView(List<TournamentMatchView> matches) {
        public TournamentRoundView {
            matches = List.copyOf(matches);
        }
    }

    public record TournamentMatchView(
            String id,
            String playerOne,
            String playerTwo,
            String winner,
            String status
    ) {
    }
}

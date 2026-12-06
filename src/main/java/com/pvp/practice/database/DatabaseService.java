package com.pvp.practice.database;

import com.pvp.practice.PracticeTournamentPlugin;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

public final class DatabaseService implements AutoCloseable {
    private static final int SCHEMA_VERSION = 2;

    private final PracticeTournamentPlugin plugin;
    private final Path databasePath;
    private final int busyTimeoutMillis;
    private final ExecutorService executor;
    private final AtomicBoolean closing = new AtomicBoolean();
    private volatile Connection connection;
    private final CompletableFuture<Void> ready;

    public DatabaseService(PracticeTournamentPlugin plugin) throws IOException {
        this.plugin = plugin;
        File configFile = new File(plugin.getDataFolder(), "database.yml");
        YamlConfiguration config = YamlConfiguration.loadConfiguration(configFile);
        String configuredPath = config.getString("storage.file", "practice.db");
        if (configuredPath == null || configuredPath.isBlank()) {
            throw new IllegalArgumentException("database.yml storage.file must not be empty");
        }

        Path dataDirectory = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
        Path resolvedPath = dataDirectory.resolve(configuredPath).normalize();
        if (!resolvedPath.startsWith(dataDirectory)) {
            throw new IllegalArgumentException("database.yml storage.file must stay inside the plugin data folder");
        }
        Path parent = resolvedPath.getParent();
        if (parent != null) {
            java.nio.file.Files.createDirectories(parent);
        }
        this.databasePath = resolvedPath;
        this.busyTimeoutMillis = Math.max(100, config.getInt("storage.busy-timeout-ms", 5000));
        this.executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "PracticeTournament-SQLite");
            thread.setDaemon(true);
            return thread;
        });
        this.ready = submitRaw(() -> {
            openAndMigrate();
            return null;
        });
    }

    public CompletableFuture<Boolean> storePlayerState(UUID playerId, byte[] payload) {
        byte[] copy = payload.clone();
        return submit(() -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT OR IGNORE INTO player_states(player_uuid, payload, saved_at) VALUES(?, ?, ?)")) {
                statement.setString(1, playerId.toString());
                statement.setBytes(2, copy);
                statement.setLong(3, System.currentTimeMillis());
                return statement.executeUpdate() == 1;
            }
        });
    }

    public CompletableFuture<Optional<byte[]>> loadPlayerState(UUID playerId) {
        return submit(() -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT payload FROM player_states WHERE player_uuid = ?")) {
                statement.setString(1, playerId.toString());
                try (ResultSet result = statement.executeQuery()) {
                    return result.next()
                            ? Optional.of(result.getBytes("payload"))
                            : Optional.empty();
                }
            }
        });
    }

    public CompletableFuture<Void> deletePlayerState(UUID playerId) {
        return submit(() -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "DELETE FROM player_states WHERE player_uuid = ?")) {
                statement.setString(1, playerId.toString());
                statement.executeUpdate();
                return null;
            }
        });
    }

    public CompletableFuture<Void> upsertPlayer(UUID playerId, String name) {
        return submit(() -> {
            upsertPlayerRow(connection, playerId, name);
            return null;
        });
    }

    public CompletableFuture<Boolean> loadPartyInvitationsPreference(UUID playerId) {
        return submit(() -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT party_invites_enabled FROM player_preferences WHERE player_uuid = ?")) {
                statement.setString(1, playerId.toString());
                try (ResultSet result = statement.executeQuery()) {
                    return !result.next() || result.getInt("party_invites_enabled") != 0;
                }
            }
        });
    }

    public CompletableFuture<Void> savePartyInvitationsPreference(
            UUID playerId,
            String playerName,
            boolean enabled
    ) {
        return submit(() -> {
            connection.setAutoCommit(false);
            try {
                upsertPlayerRow(connection, playerId, playerName);
                try (PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO player_preferences(player_uuid, party_invites_enabled)
                        VALUES(?, ?)
                        ON CONFLICT(player_uuid) DO UPDATE SET
                            party_invites_enabled = excluded.party_invites_enabled
                        """)) {
                    statement.setString(1, playerId.toString());
                    statement.setInt(2, enabled ? 1 : 0);
                    statement.executeUpdate();
                }
                connection.commit();
                return null;
            } catch (SQLException exception) {
                connection.rollback();
                throw exception;
            } finally {
                connection.setAutoCommit(true);
            }
        });
    }

    public CompletableFuture<Boolean> addFriendship(
            UUID firstId,
            String firstName,
            UUID secondId,
            String secondName
    ) {
        if (firstId.equals(secondId)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Players cannot friend themselves"));
        }
        return submit(() -> {
            connection.setAutoCommit(false);
            try {
                upsertPlayerRow(connection, firstId, firstName);
                upsertPlayerRow(connection, secondId, secondName);
                int inserted = 0;
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT OR IGNORE INTO friendships(player_uuid, friend_uuid, created_at) VALUES(?, ?, ?)")) {
                    long now = System.currentTimeMillis();
                    statement.setString(1, firstId.toString());
                    statement.setString(2, secondId.toString());
                    statement.setLong(3, now);
                    inserted += statement.executeUpdate();
                    statement.setString(1, secondId.toString());
                    statement.setString(2, firstId.toString());
                    statement.setLong(3, now);
                    inserted += statement.executeUpdate();
                }
                connection.commit();
                return inserted > 0;
            } catch (SQLException exception) {
                connection.rollback();
                throw exception;
            } finally {
                connection.setAutoCommit(true);
            }
        });
    }

    public CompletableFuture<Boolean> removeFriendship(UUID firstId, UUID secondId) {
        return submit(() -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    DELETE FROM friendships
                    WHERE (player_uuid = ? AND friend_uuid = ?)
                       OR (player_uuid = ? AND friend_uuid = ?)
                    """)) {
                statement.setString(1, firstId.toString());
                statement.setString(2, secondId.toString());
                statement.setString(3, secondId.toString());
                statement.setString(4, firstId.toString());
                return statement.executeUpdate() > 0;
            }
        });
    }

    public CompletableFuture<List<FriendEntry>> loadFriends(UUID playerId) {
        return submit(() -> {
            List<FriendEntry> friends = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT p.player_uuid, p.last_known_name
                    FROM friendships f
                    JOIN players p ON p.player_uuid = f.friend_uuid
                    WHERE f.player_uuid = ?
                    ORDER BY p.last_known_name COLLATE NOCASE, p.player_uuid
                    """)) {
                statement.setString(1, playerId.toString());
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        friends.add(new FriendEntry(
                                UUID.fromString(result.getString("player_uuid")),
                                result.getString("last_known_name")));
                    }
                }
            }
            return List.copyOf(friends);
        });
    }

    public CompletableFuture<Void> recordDuelResult(
            UUID winnerId,
            String winnerName,
            UUID loserId,
            String loserName,
            String modeId,
            String kitId,
            boolean killCredited
    ) {
        if (winnerId.equals(loserId)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Duel participants must differ"));
        }
        return submit(() -> {
            connection.setAutoCommit(false);
            try {
                upsertPlayerRow(connection, winnerId, winnerName);
                upsertPlayerRow(connection, loserId, loserName);
                updateDuelStatistics(connection, winnerId, modeId, kitId, true, killCredited);
                updateDuelStatistics(connection, loserId, modeId, kitId, false, false);
                connection.commit();
                return null;
            } catch (SQLException exception) {
                connection.rollback();
                throw exception;
            } finally {
                connection.setAutoCommit(true);
            }
        });
    }

    public CompletableFuture<Void> recordFfaElimination(
            UUID killerId,
            String killerName,
            UUID victimId,
            String victimName,
            String kitId
    ) {
        return recordFfaElimination("ffa", killerId, killerName, victimId, victimName, kitId);
    }

    public CompletableFuture<Void> recordFfaElimination(
            String modeId,
            UUID killerId,
            String killerName,
            UUID victimId,
            String victimName,
            String kitId
    ) {
        String normalizedMode = modeId == null ? "" : modeId.trim().toLowerCase(Locale.ROOT);
        if (victimId == null || kitId == null || kitId.isBlank()
                || !Set.of("ffa", "team_ffa").contains(normalizedMode)
                || (killerId != null && killerId.equals(victimId))) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid FFA elimination"));
        }
        return submit(() -> {
            connection.setAutoCommit(false);
            try {
                upsertPlayerRow(connection, victimId, victimName);
                if (killerId != null) {
                    upsertPlayerRow(connection, killerId, killerName);
                    updateFfaStatistic(connection, killerId, normalizedMode, kitId, true);
                }
                updateFfaStatistic(connection, victimId, normalizedMode, kitId, false);
                connection.commit();
                return null;
            } catch (SQLException exception) {
                connection.rollback();
                throw exception;
            } finally {
                connection.setAutoCommit(true);
            }
        });
    }

    public CompletableFuture<Void> recordMatchResults(
            String modeId,
            String kitId,
            List<MatchResult> results
    ) {
        String normalizedMode = modeId == null ? "" : modeId.trim().toLowerCase(Locale.ROOT);
        String normalizedKit = kitId == null ? "" : kitId.trim().toLowerCase(Locale.ROOT);
        if (normalizedMode.isBlank() || normalizedKit.isBlank() || results == null || results.size() < 2
                || results.stream().anyMatch(result -> result == null || result.playerId() == null
                || result.playerName() == null || result.kills() < 0 || result.deaths() < 0
                || result.outcome() < -1 || result.outcome() > 1)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid match results"));
        }
        Set<UUID> playerIds = new HashSet<>();
        for (MatchResult result : results) {
            if (!playerIds.add(result.playerId())) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("Duplicate match participant"));
            }
        }
        List<MatchResult> safeResults = List.copyOf(results);
        return submit(() -> {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO player_statistics(player_uuid, mode_id, kit_id, kills, deaths, wins, losses, rating)
                    VALUES(?, ?, ?, ?, ?, ?, ?, 1000)
                    ON CONFLICT(player_uuid, mode_id, kit_id) DO UPDATE SET
                        kills = kills + excluded.kills,
                        deaths = deaths + excluded.deaths,
                        wins = wins + excluded.wins,
                        losses = losses + excluded.losses
                    """)) {
                for (MatchResult result : safeResults) {
                    upsertPlayerRow(connection, result.playerId(), result.playerName());
                    statement.setString(1, result.playerId().toString());
                    statement.setString(2, normalizedMode);
                    statement.setString(3, normalizedKit);
                    statement.setInt(4, result.kills());
                    statement.setInt(5, result.deaths());
                    statement.setInt(6, result.outcome() == 1 ? 1 : 0);
                    statement.setInt(7, result.outcome() == -1 ? 1 : 0);
                    statement.executeUpdate();
                }
                connection.commit();
                return null;
            } catch (SQLException exception) {
                connection.rollback();
                throw exception;
            } finally {
                connection.setAutoCommit(true);
            }
        });
    }

    public CompletableFuture<Void> saveTournament(TournamentRecord tournament) {
        if (tournament == null || tournament.tournamentId() == null
                || tournament.name() == null || tournament.name().isBlank()
                || tournament.status() == null || tournament.status().isBlank()
                || tournament.configBlob() == null || tournament.configBlob().length == 0
                || tournament.participants() == null
                || tournament.participants().stream().anyMatch(participant -> participant == null
                || participant.playerId() == null || participant.status() == null
                || participant.seed() < 0)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid tournament record"));
        }
        Set<UUID> participantIds = new HashSet<>();
        for (TournamentParticipantRecord participant : tournament.participants()) {
            if (!participantIds.add(participant.playerId())) {
                return CompletableFuture.failedFuture(
                        new IllegalArgumentException("Duplicate tournament participant"));
            }
        }
        TournamentRecord safeTournament = new TournamentRecord(
                tournament.tournamentId(),
                tournament.name().trim(),
                tournament.status().trim().toUpperCase(Locale.ROOT),
                tournament.configBlob(),
                tournament.createdAt(),
                tournament.updatedAt(),
                tournament.participants()
        );
        return submit(() -> {
            connection.setAutoCommit(false);
            try (PreparedStatement tournamentStatement = connection.prepareStatement("""
                    INSERT INTO tournaments(tournament_uuid, name, status, config_blob, created_at, updated_at)
                    VALUES(?, ?, ?, ?, ?, ?)
                    ON CONFLICT(tournament_uuid) DO UPDATE SET
                        name = excluded.name,
                        status = excluded.status,
                        config_blob = excluded.config_blob,
                        updated_at = excluded.updated_at
                    """);
                 PreparedStatement clearParticipants = connection.prepareStatement(
                         "DELETE FROM tournament_participants WHERE tournament_uuid = ?");
                 PreparedStatement participantStatement = connection.prepareStatement("""
                         INSERT INTO tournament_participants(
                             tournament_uuid, participant_uuid, team_id, seed, status)
                         VALUES(?, ?, NULL, ?, ?)
                         """)) {
                tournamentStatement.setString(1, safeTournament.tournamentId().toString());
                tournamentStatement.setString(2, safeTournament.name());
                tournamentStatement.setString(3, safeTournament.status());
                tournamentStatement.setBytes(4, safeTournament.configBlob());
                tournamentStatement.setLong(5, safeTournament.createdAt());
                tournamentStatement.setLong(6, safeTournament.updatedAt());
                tournamentStatement.executeUpdate();

                clearParticipants.setString(1, safeTournament.tournamentId().toString());
                clearParticipants.executeUpdate();
                for (TournamentParticipantRecord participant : safeTournament.participants()) {
                    participantStatement.setString(1, safeTournament.tournamentId().toString());
                    participantStatement.setString(2, participant.playerId().toString());
                    participantStatement.setInt(3, participant.seed());
                    participantStatement.setString(4, participant.status());
                    participantStatement.addBatch();
                }
                participantStatement.executeBatch();
                connection.commit();
                return null;
            } catch (SQLException exception) {
                connection.rollback();
                throw exception;
            } finally {
                connection.setAutoCommit(true);
            }
        });
    }

    public CompletableFuture<List<TournamentRecord>> loadTournaments() {
        return submit(() -> {
            List<TournamentRecord> tournaments = new ArrayList<>();
            try (PreparedStatement tournamentStatement = connection.prepareStatement("""
                    SELECT tournament_uuid, name, status, config_blob, created_at, updated_at
                    FROM tournaments
                    ORDER BY created_at, tournament_uuid
                    """);
                 ResultSet tournamentRows = tournamentStatement.executeQuery();
                 PreparedStatement participantStatement = connection.prepareStatement("""
                         SELECT participant_uuid, seed, status
                         FROM tournament_participants
                         WHERE tournament_uuid = ?
                         ORDER BY seed, participant_uuid
                         """)) {
                while (tournamentRows.next()) {
                    UUID tournamentId = UUID.fromString(tournamentRows.getString("tournament_uuid"));
                    participantStatement.setString(1, tournamentId.toString());
                    List<TournamentParticipantRecord> participants = new ArrayList<>();
                    try (ResultSet participantRows = participantStatement.executeQuery()) {
                        while (participantRows.next()) {
                            participants.add(new TournamentParticipantRecord(
                                    UUID.fromString(participantRows.getString("participant_uuid")),
                                    participantRows.getInt("seed"),
                                    participantRows.getString("status")
                            ));
                        }
                    }
                    tournaments.add(new TournamentRecord(
                            tournamentId,
                            tournamentRows.getString("name"),
                            tournamentRows.getString("status"),
                            tournamentRows.getBytes("config_blob"),
                            tournamentRows.getLong("created_at"),
                            tournamentRows.getLong("updated_at"),
                            participants
                    ));
                }
            }
            return List.copyOf(tournaments);
        });
    }

    public CompletableFuture<Void> deleteTournament(UUID tournamentId) {
        if (tournamentId == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Tournament id is required"));
        }
        return submit(() -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "DELETE FROM tournaments WHERE tournament_uuid = ?")) {
                statement.setString(1, tournamentId.toString());
                statement.executeUpdate();
                return null;
            }
        });
    }

    public CompletableFuture<PlayerStatistics> loadPlayerStatistics(UUID playerId) {
        return submit(() -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT COALESCE(SUM(kills), 0) AS kills,
                           COALESCE(SUM(deaths), 0) AS deaths,
                           COALESCE(SUM(wins), 0) AS wins,
                           COALESCE(SUM(losses), 0) AS losses
                    FROM player_statistics
                    WHERE player_uuid = ?
                    """)) {
                statement.setString(1, playerId.toString());
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) {
                        throw new SQLException("Player statistics query returned no aggregate row");
                    }
                    return new PlayerStatistics(
                            result.getInt("kills"),
                            result.getInt("deaths"),
                            result.getInt("wins"),
                            result.getInt("losses"));
                }
            }
        });
    }

    public CompletableFuture<List<LeaderboardEntry>> loadLeaderboard(
            String modeId,
            String kitId,
            int limit
    ) {
        if (modeId == null || modeId.isBlank() || limit < 1 || limit > 100) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid leaderboard query"));
        }
        String normalizedMode = modeId.trim().toLowerCase(Locale.ROOT);
        String normalizedKit = kitId == null || kitId.isBlank()
                ? null
                : kitId.trim().toLowerCase(Locale.ROOT);
        return submit(() -> {
            List<LeaderboardEntry> entries = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT p.player_uuid, p.last_known_name,
                           SUM(s.kills) AS kills,
                           SUM(s.deaths) AS deaths,
                           SUM(s.wins) AS wins,
                           SUM(s.losses) AS losses,
                           MAX(s.rating) AS rating
                    FROM player_statistics s
                    JOIN players p ON p.player_uuid = s.player_uuid
                    WHERE s.mode_id = ? AND (? IS NULL OR s.kit_id = ?)
                    GROUP BY p.player_uuid, p.last_known_name
                    ORDER BY wins DESC, rating DESC, kills DESC, deaths ASC, p.player_uuid ASC
                    LIMIT ?
                    """)) {
                statement.setString(1, normalizedMode);
                statement.setString(2, normalizedKit);
                statement.setString(3, normalizedKit);
                statement.setInt(4, limit);
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        entries.add(new LeaderboardEntry(
                                UUID.fromString(result.getString("player_uuid")),
                                result.getString("last_known_name"),
                                result.getInt("kills"),
                                result.getInt("deaths"),
                                result.getInt("wins"),
                                result.getInt("losses"),
                                result.getInt("rating")));
                    }
                }
            }
            return List.copyOf(entries);
        });
    }

    public CompletableFuture<Void> saveArenaDefinition(
            String arenaId,
            UUID worldId,
            byte[] configuration,
            String state
    ) {
        byte[] copy = configuration.clone();
        return submit(() -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO arenas(arena_id, world_uuid, config_blob, state, updated_at)
                    VALUES(?, ?, ?, ?, ?)
                    ON CONFLICT(arena_id) DO UPDATE SET
                        world_uuid = excluded.world_uuid,
                        config_blob = excluded.config_blob,
                        state = excluded.state,
                        updated_at = excluded.updated_at
                    """)) {
                statement.setString(1, arenaId);
                statement.setString(2, worldId.toString());
                statement.setBytes(3, copy);
                statement.setString(4, state);
                statement.setLong(5, System.currentTimeMillis());
                statement.executeUpdate();
                return null;
            }
        });
    }

    public CompletableFuture<Void> saveArenaRecovery(
            String arenaId,
            UUID worldId,
            byte[] snapshot,
            String status
    ) {
        byte[] copy = snapshot.clone();
        return submit(() -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO arena_recovery(arena_id, world_uuid, snapshot, status, updated_at)
                    VALUES(?, ?, ?, ?, ?)
                    ON CONFLICT(arena_id) DO UPDATE SET
                        world_uuid = excluded.world_uuid,
                        snapshot = excluded.snapshot,
                        status = excluded.status,
                        updated_at = excluded.updated_at
                    """)) {
                statement.setString(1, arenaId);
                statement.setString(2, worldId.toString());
                statement.setBytes(3, copy);
                statement.setString(4, status);
                statement.setLong(5, System.currentTimeMillis());
                statement.executeUpdate();
                return null;
            }
        });
    }

    public CompletableFuture<Void> deleteArenaRecovery(String arenaId) {
        return submit(() -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "DELETE FROM arena_recovery WHERE arena_id = ?")) {
                statement.setString(1, arenaId);
                statement.executeUpdate();
                return null;
            }
        });
    }

    public CompletableFuture<List<ArenaRecoveryRecord>> loadPendingArenaRecoveries() {
        return submit(() -> {
            List<ArenaRecoveryRecord> records = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT arena_id, world_uuid, snapshot, status FROM arena_recovery "
                            + "WHERE status IN ('IN_USE', 'RESETTING') ORDER BY arena_id");
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    records.add(new ArenaRecoveryRecord(
                            result.getString("arena_id"),
                            UUID.fromString(result.getString("world_uuid")),
                            result.getBytes("snapshot"),
                            result.getString("status")));
                }
            }
            return List.copyOf(records);
        });
    }

    public CompletableFuture<List<ArenaRecoveryRecord>> loadArenaRecoveries() {
        return submit(() -> {
            List<ArenaRecoveryRecord> records = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT arena_id, world_uuid, snapshot, status FROM arena_recovery ORDER BY arena_id");
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    records.add(new ArenaRecoveryRecord(
                            result.getString("arena_id"),
                            UUID.fromString(result.getString("world_uuid")),
                            result.getBytes("snapshot"),
                            result.getString("status")));
                }
            }
            return List.copyOf(records);
        });
    }

    public CompletableFuture<Void> updateArenaStatus(String arenaId, String status) {
        return submit(() -> {
            connection.setAutoCommit(false);
            try (PreparedStatement arenaStatement = connection.prepareStatement(
                    "UPDATE arenas SET state = ?, updated_at = ? WHERE arena_id = ?");
                 PreparedStatement recoveryStatement = connection.prepareStatement(
                         "UPDATE arena_recovery SET status = ?, updated_at = ? WHERE arena_id = ?")) {
                long now = System.currentTimeMillis();
                arenaStatement.setString(1, status);
                arenaStatement.setLong(2, now);
                arenaStatement.setString(3, arenaId);
                recoveryStatement.setString(1, status);
                recoveryStatement.setLong(2, now);
                recoveryStatement.setString(3, arenaId);
                if (arenaStatement.executeUpdate() != 1 || recoveryStatement.executeUpdate() != 1) {
                    throw new SQLException("Arena or recovery record missing for " + arenaId);
                }
                connection.commit();
                return null;
            } catch (SQLException exception) {
                connection.rollback();
                throw exception;
            } finally {
                connection.setAutoCommit(true);
            }
        });
    }

    public CompletableFuture<Void> updateArenaRecoveryStatus(String arenaId, String status) {
        return submit(() -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE arena_recovery SET status = ?, updated_at = ? WHERE arena_id = ?")) {
                statement.setString(1, status);
                statement.setLong(2, System.currentTimeMillis());
                statement.setString(3, arenaId);
                statement.executeUpdate();
                return null;
            }
        });
    }

    public Path getDatabasePath() {
        return databasePath;
    }

    public CompletableFuture<Void> ready() {
        return ready;
    }

    private void openAndMigrate() throws SQLException {
        connection = DriverManager.getConnection("jdbc:sqlite:" + databasePath);
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys = ON");
            statement.execute("PRAGMA journal_mode = WAL");
            statement.execute("PRAGMA synchronous = FULL");
            statement.execute("PRAGMA busy_timeout = " + busyTimeoutMillis);
        }
        migrate();
        plugin.getLogger().info("SQLite ready at " + databasePath.getFileName());
    }

    private void migrate() throws SQLException {
        int currentVersion;
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("PRAGMA user_version")) {
            currentVersion = result.next() ? result.getInt(1) : 0;
        }
        if (currentVersion > SCHEMA_VERSION) {
            throw new SQLException("Database schema version " + currentVersion
                    + " is newer than supported version " + SCHEMA_VERSION);
        }
        if (currentVersion == SCHEMA_VERSION) {
            return;
        }

        connection.setAutoCommit(false);
        try (Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS players (
                        player_uuid TEXT PRIMARY KEY NOT NULL,
                        last_known_name TEXT NOT NULL DEFAULT '',
                        first_seen_at INTEGER NOT NULL,
                        last_seen_at INTEGER NOT NULL
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS player_states (
                        player_uuid TEXT PRIMARY KEY NOT NULL,
                        payload BLOB NOT NULL,
                        saved_at INTEGER NOT NULL
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS player_statistics (
                        player_uuid TEXT NOT NULL,
                        mode_id TEXT NOT NULL,
                        kit_id TEXT NOT NULL,
                        kills INTEGER NOT NULL DEFAULT 0 CHECK(kills >= 0),
                        deaths INTEGER NOT NULL DEFAULT 0 CHECK(deaths >= 0),
                        wins INTEGER NOT NULL DEFAULT 0 CHECK(wins >= 0),
                        losses INTEGER NOT NULL DEFAULT 0 CHECK(losses >= 0),
                        rating INTEGER NOT NULL DEFAULT 1000,
                        PRIMARY KEY(player_uuid, mode_id, kit_id),
                        FOREIGN KEY(player_uuid) REFERENCES players(player_uuid) ON DELETE CASCADE
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS friendships (
                        player_uuid TEXT NOT NULL,
                        friend_uuid TEXT NOT NULL,
                        created_at INTEGER NOT NULL,
                        PRIMARY KEY(player_uuid, friend_uuid),
                        CHECK(player_uuid <> friend_uuid),
                        FOREIGN KEY(player_uuid) REFERENCES players(player_uuid) ON DELETE CASCADE,
                        FOREIGN KEY(friend_uuid) REFERENCES players(player_uuid) ON DELETE CASCADE
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS player_preferences (
                        player_uuid TEXT PRIMARY KEY NOT NULL,
                        party_invites_enabled INTEGER NOT NULL DEFAULT 1
                            CHECK(party_invites_enabled IN (0, 1)),
                        FOREIGN KEY(player_uuid) REFERENCES players(player_uuid) ON DELETE CASCADE
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS arenas (
                        arena_id TEXT PRIMARY KEY NOT NULL,
                        world_uuid TEXT NOT NULL,
                        config_blob BLOB NOT NULL,
                        state TEXT NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS arena_recovery (
                        arena_id TEXT PRIMARY KEY NOT NULL,
                        world_uuid TEXT NOT NULL,
                        snapshot BLOB NOT NULL,
                        status TEXT NOT NULL,
                        updated_at INTEGER NOT NULL,
                        FOREIGN KEY(arena_id) REFERENCES arenas(arena_id) ON DELETE CASCADE
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS matches (
                        match_uuid TEXT PRIMARY KEY NOT NULL,
                        system TEXT NOT NULL CHECK(system IN ('PRACTICE', 'TOURNAMENT', 'FFA')),
                        mode_id TEXT NOT NULL,
                        kit_id TEXT NOT NULL,
                        arena_id TEXT,
                        state TEXT NOT NULL,
                        created_at INTEGER NOT NULL,
                        finished_at INTEGER
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS match_participants (
                        match_uuid TEXT NOT NULL,
                        player_uuid TEXT NOT NULL,
                        team_number INTEGER NOT NULL,
                        outcome TEXT,
                        PRIMARY KEY(match_uuid, player_uuid),
                        FOREIGN KEY(match_uuid) REFERENCES matches(match_uuid) ON DELETE CASCADE
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS tournaments (
                        tournament_uuid TEXT PRIMARY KEY NOT NULL,
                        name TEXT NOT NULL,
                        status TEXT NOT NULL,
                        config_blob BLOB NOT NULL,
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS tournament_participants (
                        tournament_uuid TEXT NOT NULL,
                        participant_uuid TEXT NOT NULL,
                        team_id TEXT,
                        seed INTEGER,
                        status TEXT NOT NULL,
                        PRIMARY KEY(tournament_uuid, participant_uuid),
                        FOREIGN KEY(tournament_uuid) REFERENCES tournaments(tournament_uuid) ON DELETE CASCADE
                    )
                    """);
            statement.execute("CREATE INDEX IF NOT EXISTS idx_stats_leaderboard "
                    + "ON player_statistics(mode_id, kit_id, rating DESC)");
            statement.execute("CREATE INDEX IF NOT EXISTS idx_matches_system_state "
                    + "ON matches(system, state)");
            statement.execute("PRAGMA user_version = " + SCHEMA_VERSION);
            connection.commit();
        } catch (SQLException exception) {
            connection.rollback();
            throw exception;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    private void upsertPlayerRow(Connection target, UUID playerId, String name) throws SQLException {
        long now = System.currentTimeMillis();
        try (PreparedStatement statement = target.prepareStatement("""
                INSERT INTO players(player_uuid, last_known_name, first_seen_at, last_seen_at)
                VALUES(?, ?, ?, ?)
                ON CONFLICT(player_uuid) DO UPDATE SET
                    last_known_name = excluded.last_known_name,
                    last_seen_at = excluded.last_seen_at
                """)) {
            statement.setString(1, playerId.toString());
            statement.setString(2, name);
            statement.setLong(3, now);
            statement.setLong(4, now);
            statement.executeUpdate();
        }
    }

    private void updateDuelStatistics(
            Connection target,
            UUID playerId,
            String modeId,
            String kitId,
            boolean won,
            boolean killCredited
    ) throws SQLException {
        String sql = won
                ? """
                  INSERT INTO player_statistics(player_uuid, mode_id, kit_id, kills, deaths, wins, losses, rating)
                  VALUES(?, ?, ?, ?, 0, 1, 0, 1000)
                  ON CONFLICT(player_uuid, mode_id, kit_id) DO UPDATE SET
                      kills = kills + excluded.kills,
                      wins = wins + 1
                  """
                : """
                  INSERT INTO player_statistics(player_uuid, mode_id, kit_id, kills, deaths, wins, losses, rating)
                  VALUES(?, ?, ?, 0, 1, 0, 1, 1000)
                  ON CONFLICT(player_uuid, mode_id, kit_id) DO UPDATE SET
                      deaths = deaths + 1,
                      losses = losses + 1
                  """;
        try (PreparedStatement statement = target.prepareStatement(sql)) {
            statement.setString(1, playerId.toString());
            statement.setString(2, modeId);
            statement.setString(3, kitId);
            if (won) {
                statement.setInt(4, killCredited ? 1 : 0);
            }
            statement.executeUpdate();
        }
    }

    private void updateFfaStatistic(
            Connection target,
            UUID playerId,
            String modeId,
            String kitId,
            boolean kill
    )
            throws SQLException {
        try (PreparedStatement statement = target.prepareStatement("""
                INSERT INTO player_statistics(player_uuid, mode_id, kit_id, kills, deaths, wins, losses, rating)
                VALUES(?, ?, ?, ?, ?, 0, 0, 1000)
                ON CONFLICT(player_uuid, mode_id, kit_id) DO UPDATE SET
                    kills = kills + excluded.kills,
                    deaths = deaths + excluded.deaths
                """)) {
            statement.setString(1, playerId.toString());
            statement.setString(2, modeId);
            statement.setString(3, kitId.trim().toLowerCase(Locale.ROOT));
            statement.setInt(4, kill ? 1 : 0);
            statement.setInt(5, kill ? 0 : 1);
            statement.executeUpdate();
        }
    }

    private <T> CompletableFuture<T> submit(SqlOperation<T> operation) {
        if (closing.get()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Database is shutting down"));
        }
        return ready.thenCompose(ignored -> submitRaw(operation));
    }

    private <T> CompletableFuture<T> submitRaw(SqlOperation<T> operation) {
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            executor.execute(() -> {
                try {
                    future.complete(operation.run());
                } catch (Exception exception) {
                    future.completeExceptionally(exception);
                }
            });
        } catch (RejectedExecutionException exception) {
            future.completeExceptionally(exception);
        }
        return future;
    }

    @Override
    public void close() {
        if (!closing.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    if (connection != null && !connection.isClosed()) {
                        connection.close();
                    }
                } catch (SQLException exception) {
                    plugin.getLogger().log(Level.SEVERE, "Failed to close SQLite connection", exception);
                } finally {
                    executor.shutdown();
                }
            });
        } catch (RejectedExecutionException exception) {
            plugin.getLogger().log(Level.SEVERE, "SQLite executor rejected connection close", exception);
            executor.shutdown();
        }
    }

    @FunctionalInterface
    private interface SqlOperation<T> {
        T run() throws Exception;
    }

    public record ArenaRecoveryRecord(String arenaId, UUID worldId, byte[] snapshot, String status) {
        public ArenaRecoveryRecord {
            snapshot = snapshot.clone();
        }

        @Override
        public byte[] snapshot() {
            return snapshot.clone();
        }

    }

    public record PlayerStatistics(int kills, int deaths, int wins, int losses) {
    }

    public record LeaderboardEntry(
            UUID playerId,
            String lastKnownName,
            int kills,
            int deaths,
            int wins,
            int losses,
            int rating
    ) {
    }

    public record FriendEntry(UUID playerId, String lastKnownName) {
    }

    public record MatchResult(
            UUID playerId,
            String playerName,
            int kills,
            int deaths,
            int outcome
    ) {
    }

    public record TournamentParticipantRecord(UUID playerId, int seed, String status) {
    }

    public record TournamentRecord(
            UUID tournamentId,
            String name,
            String status,
            byte[] configBlob,
            long createdAt,
            long updatedAt,
            List<TournamentParticipantRecord> participants
    ) {
        public TournamentRecord {
            configBlob = configBlob == null ? null : configBlob.clone();
            participants = participants == null ? null : List.copyOf(participants);
        }

        @Override
        public byte[] configBlob() {
            return configBlob == null ? null : configBlob.clone();
        }
    }
}

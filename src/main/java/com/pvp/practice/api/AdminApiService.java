package com.pvp.practice.api;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.arena.ArenaService;
import com.pvp.practice.database.DatabaseService;
import com.pvp.practice.tournament.TournamentService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Bukkit;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;

public final class AdminApiService implements AutoCloseable {
    private static final String API_PREFIX = "/api/v1";
    private static final int MAX_REQUEST_BYTES = 16_384;
    private static final int MAX_REQUESTS_PER_MINUTE = 240;

    private final PracticeTournamentPlugin plugin;
    private final String token;
    private final int maximumRequestBytes;
    private final Map<String, RequestWindow> requestWindows = new HashMap<>();
    private final Gson gson = new Gson();
    private final HttpServer server;
    private final ExecutorService executor;

    public AdminApiService(PracticeTournamentPlugin plugin) throws IOException {
        this.plugin = plugin;
        token = plugin.getConfig().getString("api.token", "").trim();
        if (token.length() < 32) {
            throw new IllegalArgumentException("api.token must contain at least 32 characters");
        }
        maximumRequestBytes = Math.max(1024, Math.min(MAX_REQUEST_BYTES,
                plugin.getConfig().getInt("api.max-request-bytes", MAX_REQUEST_BYTES)));
        int port = plugin.getConfig().getInt("api.port", 8765);
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("api.port must be between 1 and 65535");
        }
        String bindAddress = plugin.getConfig().getString("api.bind-address", "127.0.0.1").trim();
        if (bindAddress.isBlank()) {
            throw new IllegalArgumentException("api.bind-address must not be empty");
        }
        InetAddress address = InetAddress.getByName(bindAddress);
        server = HttpServer.create(new InetSocketAddress(address, port), 32);
        executor = Executors.newFixedThreadPool(4, task -> {
            Thread thread = new Thread(task, "PracticeTournament-AdminAPI");
            thread.setDaemon(true);
            return thread;
        });
        server.createContext(API_PREFIX, this::handle);
        server.setExecutor(executor);
    }

    public void start() {
        server.start();
        plugin.getLogger().info("Authenticated admin API listening on "
                + server.getAddress().getAddress().getHostAddress() + ":" + server.getAddress().getPort());
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    private void handle(HttpExchange exchange) {
        try {
            if (!withinRateLimit(exchange.getRemoteAddress().getAddress().getHostAddress())) {
                respond(exchange, 429, Map.of("error", "rate_limit_exceeded"));
                return;
            }
            if (!isAuthorized(exchange.getRequestHeaders().getFirst("Authorization"))) {
                respond(exchange, 401, Map.of("error", "unauthorized"));
                return;
            }
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath().substring(API_PREFIX.length());
            if (method.equals("GET") && path.equals("/snapshot")) {
                respond(exchange, 200, callOnMain(this::createSnapshot));
                return;
            }
            if (method.equals("GET") && path.equals("/leaderboard")) {
                respond(exchange, 200, loadLeaderboard(exchange));
                return;
            }
            if (!method.equals("POST")) {
                respond(exchange, 405, Map.of("error", "method_not_allowed"));
                return;
            }
            JsonObject body = readJson(exchange);
            if (path.equals("/tournaments")) {
                createTournament(body);
            } else if (path.startsWith("/tournaments/")) {
                tournamentAction(path, body);
            } else if (path.startsWith("/arenas/")) {
                arenaAction(path, body);
            } else if (path.equals("/configuration")) {
                updateConfiguration(body);
            } else {
                respond(exchange, 404, Map.of("error", "not_found"));
                return;
            }
            respond(exchange, 202, Map.of("accepted", true));
        } catch (RequestException exception) {
            respond(exchange, exception.statusCode, Map.of("error", exception.getMessage()));
        } catch (TimeoutException exception) {
            respond(exchange, 503, Map.of("error", "server_thread_timeout"));
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof RequestException requestException) {
                respond(exchange, requestException.statusCode, Map.of("error", requestException.getMessage()));
            } else if (cause instanceof IllegalArgumentException) {
                respond(exchange, 400, Map.of("error", "invalid_request"));
            } else if (cause instanceof IllegalStateException) {
                respond(exchange, 409, Map.of("error", "operation_not_available"));
            } else {
                plugin.getLogger().log(Level.SEVERE, "Admin API operation failed", cause);
                respond(exchange, 500, Map.of("error", "internal_error"));
            }
        } catch (JsonParseException | IllegalStateException | IllegalArgumentException exception) {
            respond(exchange, 400, Map.of("error", "invalid_request"));
        } catch (Exception exception) {
            plugin.getLogger().log(Level.SEVERE, "Admin API request failed", exception);
            respond(exchange, 500, Map.of("error", "internal_error"));
        } finally {
            exchange.close();
        }
    }

    private Map<String, Object> createSnapshot() {
        Map<String, Object> snapshot = new HashMap<>();
        Map<String, Object> serverInfo = new HashMap<>();
        serverInfo.put("name", Bukkit.getServer().getName());
        serverInfo.put("version", Bukkit.getServer().getVersion());
        serverInfo.put("pluginVersion", plugin.getPluginMeta().getVersion());
        serverInfo.put("online", Bukkit.getOnlinePlayers().size());
        serverInfo.put("maxPlayers", Bukkit.getMaxPlayers());
        serverInfo.put("players", Bukkit.getOnlinePlayers().stream()
                .map(player -> Map.of("id", player.getUniqueId().toString(), "name", player.getName()))
                .toList());
        snapshot.put("server", serverInfo);
        snapshot.put("arenas", plugin.getArenaService().getAdminSnapshot());
        TournamentService tournamentService = plugin.getTournamentService();
        snapshot.put("tournamentsLoaded", tournamentService.isLoaded());
        snapshot.put("tournaments", tournamentService.getAdminSnapshot());
        snapshot.put("kits", plugin.getKitService().getEnabledIds().stream().sorted().toList());
        snapshot.put("configuration", safeConfigurationSnapshot());
        snapshot.put("capturedAt", System.currentTimeMillis());
        return snapshot;
    }

    private Map<String, Object> safeConfigurationSnapshot() {
        Map<String, Object> values = new HashMap<>();
        values.put("ffa.maximum-players", plugin.getConfig().getInt("ffa.maximum-players", 16));
        values.put("duel.invitation-expiry-seconds",
                plugin.getConfig().getLong("duel.invitation-expiry-seconds", 60L));
        values.put("friends.invitation-expiry-seconds",
                plugin.getConfig().getLong("friends.invitation-expiry-seconds", 60L));
        return values;
    }

    private List<DatabaseService.LeaderboardEntry> loadLeaderboard(HttpExchange exchange) throws Exception {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String mode = query.getOrDefault("mode", "").toLowerCase(java.util.Locale.ROOT);
        String kit = query.getOrDefault("kit", "");
        int limit;
        try {
            limit = Integer.parseInt(query.getOrDefault("limit", "10"));
        } catch (NumberFormatException exception) {
            throw new RequestException(400, "invalid_limit");
        }
        if (!List.of("1v1", "2v2", "3v3", "ffa", "team_ffa").contains(mode)
                || limit < 1 || limit > 50
                || (!kit.isBlank() && !kit.matches("[a-z0-9_-]{1,32}"))) {
            throw new RequestException(400, "invalid_leaderboard_query");
        }
        return plugin.getDatabaseService().loadLeaderboard(mode, kit, limit)
                .get(5, TimeUnit.SECONDS);
    }

    private void createTournament(JsonObject body) throws Exception {
        String name = requiredString(body, "name");
        String kit = requiredString(body, "kit");
        callOnMain(() -> {
            TournamentService tournaments = plugin.getTournamentService();
            if (!tournaments.isLoaded()) {
                throw new RequestException(503, "tournaments_not_loaded");
            }
            if (!name.matches("[a-z0-9][a-z0-9_-]{0,23}")
                    || !plugin.getKitService().isCompatible(kit, "1v1")) {
                throw new RequestException(400, "invalid_tournament");
            }
            if (tournaments.getTournamentNames().contains(name.toLowerCase(java.util.Locale.ROOT))) {
                throw new RequestException(409, "tournament_already_exists");
            }
            tournaments.create(Bukkit.getConsoleSender(), name, kit);
            return null;
        });
    }

    private void tournamentAction(String path, JsonObject body) throws Exception {
        String[] parts = path.split("/");
        if (parts.length != 4) {
            throw new RequestException(404, "not_found");
        }
        String name = decodePathPart(parts[2]);
        String action = parts[3];
        callOnMain(() -> {
            TournamentService tournaments = plugin.getTournamentService();
            if (!tournaments.isLoaded()) {
                throw new RequestException(503, "tournaments_not_loaded");
            }
            List<TournamentService.TournamentAdminView> snapshot = tournaments.getAdminSnapshot();
            TournamentService.TournamentAdminView selected = snapshot.stream()
                    .filter(tournament -> tournament.name().equalsIgnoreCase(name))
                    .findFirst()
                    .orElseThrow(() -> new RequestException(404, "tournament_not_found"));
            switch (action) {
                case "start" -> {
                    if (!selected.status().equals("open") || selected.participants().size() < 2) {
                        throw new RequestException(409, "tournament_cannot_start");
                    }
                    var onlineIds = Bukkit.getOnlinePlayers().stream()
                            .map(player -> player.getUniqueId().toString())
                            .collect(java.util.stream.Collectors.toSet());
                    if (selected.participants().stream().anyMatch(participant ->
                            !onlineIds.contains(participant.id()))) {
                        throw new RequestException(409, "participants_not_online");
                    }
                    tournaments.start(Bukkit.getConsoleSender(), name);
                }
                case "resume" -> {
                    if (!selected.status().equals("paused")) {
                        throw new RequestException(409, "tournament_not_paused");
                    }
                    if (snapshot.stream().anyMatch(tournament -> tournament != selected
                            && tournament.status().equals("running"))) {
                        throw new RequestException(409, "another_tournament_is_running");
                    }
                    tournaments.resume(Bukkit.getConsoleSender(), name);
                }
                case "cancel" -> {
                    if (selected.status().equals("completed") || selected.status().equals("cancelled")
                            || selected.status().equals("running")) {
                        throw new RequestException(409, "tournament_cannot_cancel");
                    }
                    tournaments.cancel(Bukkit.getConsoleSender(), name);
                }
                default -> throw new RequestException(404, "not_found");
            }
            return null;
        });
    }

    private void arenaAction(String path, JsonObject body) throws Exception {
        String[] parts = path.split("/");
        if (parts.length != 4) {
            throw new RequestException(404, "not_found");
        }
        String id = decodePathPart(parts[2]);
        String action = parts[3];
        CompletableFuture<Void> operation = callOnMain(() -> {
            ArenaService arenas = plugin.getArenaService();
            return switch (action) {
                case "enable" -> arenas.setEnabledFromApi(id, true);
                case "disable" -> arenas.setEnabledFromApi(id, false);
                case "reset" -> arenas.resetByAdmin(id);
                case "compatibility" -> arenas.configureCompatibilityFromApi(
                        id, requiredStringList(body, "modes"), requiredStringList(body, "kits"));
                default -> throw new RequestException(404, "not_found");
            };
        });
        operation.get(30, TimeUnit.SECONDS);
    }

    private void updateConfiguration(JsonObject body) throws Exception {
        String key = requiredString(body, "key");
        if (!body.has("value") || !body.get("value").isJsonPrimitive()
                || !body.getAsJsonPrimitive("value").isNumber()) {
            throw new RequestException(400, "numeric_value_required");
        }
        int value;
        try {
            value = body.get("value").getAsBigDecimal().intValueExact();
        } catch (ArithmeticException | NumberFormatException exception) {
            throw new RequestException(400, "invalid_value");
        }
        int minimum;
        int maximum;
        switch (key) {
            case "ffa.maximum-players" -> {
                minimum = 2;
                maximum = 64;
            }
            case "duel.invitation-expiry-seconds", "friends.invitation-expiry-seconds" -> {
                minimum = 5;
                maximum = 3600;
            }
            default -> throw new RequestException(400, "configuration_key_not_allowed");
        }
        if (value < minimum || value > maximum) {
            throw new RequestException(400, "value_out_of_range");
        }
        callOnMain(() -> {
            plugin.getConfig().set(key, value);
            plugin.saveConfig();
            return null;
        });
    }

    private JsonObject readJson(HttpExchange exchange) throws IOException {
        byte[] bytes = exchange.getRequestBody().readNBytes(maximumRequestBytes + 1);
        if (bytes.length > maximumRequestBytes) {
            throw new RequestException(413, "request_too_large");
        }
        if (bytes.length == 0) {
            return new JsonObject();
        }
        JsonObject body = gson.fromJson(new String(bytes, StandardCharsets.UTF_8), JsonObject.class);
        if (body == null) {
            throw new RequestException(400, "invalid_json");
        }
        return body;
    }

    private String requiredString(JsonObject body, String key) {
        if (!body.has(key) || !body.get(key).isJsonPrimitive()
                || !body.getAsJsonPrimitive(key).isString()) {
            throw new RequestException(400, "missing_" + key);
        }
        String value = body.get(key).getAsString().trim();
        if (value.isBlank() || value.length() > 64) {
            throw new RequestException(400, "invalid_" + key);
        }
        return value;
    }

    private List<String> requiredStringList(JsonObject body, String key) {
        if (!body.has(key) || !body.get(key).isJsonArray()) {
            throw new RequestException(400, "missing_" + key);
        }
        List<String> values = new ArrayList<>();
        body.getAsJsonArray(key).forEach(value -> {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                throw new RequestException(400, "invalid_" + key);
            }
            values.add(value.getAsString());
        });
        if (values.size() > 32) {
            throw new RequestException(400, "too_many_" + key);
        }
        return List.copyOf(values);
    }

    private Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> values = new HashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return values;
        }
        for (String part : rawQuery.split("&")) {
            String[] pair = part.split("=", 2);
            String key = URLDecoder.decode(pair[0], StandardCharsets.UTF_8);
            String value = pair.length == 2 ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8) : "";
            if (values.putIfAbsent(key, value) != null) {
                throw new RequestException(400, "duplicate_query_parameter");
            }
        }
        return values;
    }

    private String decodePathPart(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException exception) {
            throw new RequestException(400, "invalid_path");
        }
    }

    private <T> T callOnMain(java.util.concurrent.Callable<T> operation) throws Exception {
        if (Bukkit.isPrimaryThread()) {
            return operation.call();
        }
        return Bukkit.getScheduler().callSyncMethod(plugin, operation).get(5, TimeUnit.SECONDS);
    }

    private boolean isAuthorized(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return false;
        }
        byte[] expected = sha256(token);
        byte[] supplied = sha256(authorization.substring("Bearer ".length()).trim());
        return MessageDigest.isEqual(expected, supplied);
    }

    private boolean withinRateLimit(String address) {
        long now = System.currentTimeMillis();
        synchronized (requestWindows) {
            RequestWindow window = requestWindows.get(address);
            if (window == null || now - window.startedAt >= 60_000) {
                if (requestWindows.size() >= 2048) {
                    requestWindows.entrySet().removeIf(entry -> now - entry.getValue().startedAt >= 60_000);
                    if (requestWindows.size() >= 2048 && !requestWindows.containsKey(address)) {
                        return false;
                    }
                }
                requestWindows.put(address, new RequestWindow(now, 1));
                return true;
            }
            if (window.count >= MAX_REQUESTS_PER_MINUTE) {
                return false;
            }
            window.count++;
            return true;
        }
    }

    private byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private void respond(HttpExchange exchange, int status, Object body) {
        byte[] bytes = gson.toJson(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        try {
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        } catch (IOException exception) {
            plugin.getLogger().log(Level.FINE, "Could not return an admin API response", exception);
        }
    }

    private static final class RequestWindow {
        private final long startedAt;
        private int count;

        private RequestWindow(long startedAt, int count) {
            this.startedAt = startedAt;
            this.count = count;
        }
    }

    private static final class RequestException extends RuntimeException {
        private final int statusCode;

        private RequestException(int statusCode, String message) {
            super(message);
            this.statusCode = statusCode;
        }
    }
}

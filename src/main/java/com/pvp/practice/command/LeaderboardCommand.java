package com.pvp.practice.command;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.database.DatabaseService;
import com.pvp.practice.kit.KitService;
import net.kyori.adventure.text.Component;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Level;

public final class LeaderboardCommand implements CommandExecutor, TabCompleter {
    private static final Set<String> SUPPORTED_MODES = Set.of("1v1", "2v2", "3v3", "ffa", "team_ffa");
    private final PracticeTournamentPlugin plugin;
    private final KitService kitService;

    public LeaderboardCommand(PracticeTournamentPlugin plugin, KitService kitService) {
        this.plugin = plugin;
        this.kitService = kitService;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player viewer)) {
            sender.sendMessage(plugin.message("players-only"));
            return true;
        }
        if (args.length > 2) {
            viewer.sendMessage(plugin.message("leaderboard-help"));
            return true;
        }
        String modeId = "1v1";
        String kitId = null;
        if (args.length == 1) {
            if (SUPPORTED_MODES.contains(args[0].toLowerCase(Locale.ROOT))) {
                modeId = args[0].toLowerCase(Locale.ROOT);
            } else {
                kitId = args[0].toLowerCase(Locale.ROOT);
            }
        } else if (args.length == 2) {
            modeId = args[0].toLowerCase(Locale.ROOT);
            kitId = args[1].toLowerCase(Locale.ROOT);
            if (!SUPPORTED_MODES.contains(modeId)) {
                viewer.sendMessage(plugin.message("leaderboard-help"));
                return true;
            }
        }
        if (kitId != null && !kitService.isCompatible(kitId, modeId)) {
            viewer.sendMessage(plugin.message("duel-invalid-kit"));
            return true;
        }

        String selectedModeId = modeId;
        String selectedKitId = kitId;
        plugin.getDatabaseService().loadLeaderboard(selectedModeId, selectedKitId, 10)
                .whenComplete((entries, exception) ->
                        displayLeaderboard(viewer, selectedModeId, selectedKitId, entries, exception));
        return true;
    }

    private void displayLeaderboard(
            Player viewer,
            String modeId,
            String kitId,
            List<DatabaseService.LeaderboardEntry> entries,
            Throwable exception
    ) {
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (!viewer.isOnline()) {
                    return;
                }
                if (exception != null) {
                    plugin.getLogger().log(Level.SEVERE,
                            "Could not load the " + modeId + " leaderboard", exception);
                    viewer.sendMessage(plugin.message("leaderboard-failed"));
                    return;
                }
                if (entries.isEmpty()) {
                    viewer.sendMessage(plugin.message("leaderboard-empty"));
                    return;
                }
                String titleKey = switch (modeId) {
                    case "ffa" -> "ffa-leaderboard-header";
                    case "2v2" -> "team-2v2-leaderboard-header";
                    case "3v3" -> "team-3v3-leaderboard-header";
                    case "team_ffa" -> "team-ffa-leaderboard-header";
                    default -> "leaderboard-header";
                };
                Component title = plugin.message(titleKey);
                if (kitId != null) {
                    title = title.append(Component.text(" (" + kitId + ")"));
                }
                viewer.sendMessage(title);
                for (int index = 0; index < entries.size(); index++) {
                    DatabaseService.LeaderboardEntry entry = entries.get(index);
                    String name = entry.lastKnownName().isBlank()
                            ? entry.playerId().toString()
                            : entry.lastKnownName();
                    viewer.sendMessage(Component.text((index + 1) + ". " + name
                            + " - victorias: " + entry.wins()
                            + ", bajas: " + entry.kills()
                            + ", derrotas: " + entry.losses()));
                }
            });
        } catch (RuntimeException schedulerException) {
            plugin.getLogger().log(Level.SEVERE, "Could not schedule leaderboard display", schedulerException);
        }
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender,
            Command command,
            String alias,
            String[] args
    ) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return java.util.stream.Stream.concat(
                            SUPPORTED_MODES.stream(),
                            kitService.getEnabledIds().stream()
                                    .filter(id -> SUPPORTED_MODES.stream()
                                            .anyMatch(mode -> kitService.isCompatible(id, mode))))
                    .distinct()
                    .filter(id -> id.startsWith(prefix))
                    .toList();
        }
        if (args.length == 2 && SUPPORTED_MODES.contains(args[0].toLowerCase(Locale.ROOT))) {
            String modeId = args[0].toLowerCase(Locale.ROOT);
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return kitService.getEnabledIds().stream()
                    .filter(id -> id.startsWith(prefix) && kitService.isCompatible(id, modeId))
                    .toList();
        }
        return List.of();
    }
}

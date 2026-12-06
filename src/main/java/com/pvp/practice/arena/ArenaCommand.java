package com.pvp.practice.arena;

import com.pvp.practice.PracticeTournamentPlugin;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class ArenaCommand implements CommandExecutor, TabCompleter {
    private static final List<String> SUBCOMMANDS = List.of(
            "crear", "esquina1", "esquina2", "aparicion", "limpiarapariciones",
            "instantanea", "configurar", "habilitar", "deshabilitar", "restaurar", "listar", "estado");

    private final PracticeTournamentPlugin plugin;
    private final ArenaService arenaService;

    public ArenaCommand(PracticeTournamentPlugin plugin, ArenaService arenaService) {
        this.plugin = plugin;
        this.arenaService = arenaService;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(plugin.message("players-only"));
            return true;
        }
        if (!player.hasPermission("practice.admin.arena")) {
            player.sendMessage(plugin.message("no-permission"));
            return true;
        }
        if (args.length == 0) {
            help(player);
            return true;
        }

        String subcommand = args[0].toLowerCase(Locale.ROOT);
        switch (subcommand) {
            case "create", "crear" -> {
                if (args.length != 2) return invalid(player);
                arenaService.create(player, args[1]);
            }
            case "pos1", "esquina1", "pos2", "esquina2" -> {
                if (args.length != 2) return invalid(player);
                arenaService.setCorner(player, args[1],
                        subcommand.equals("pos1") || subcommand.equals("esquina1"));
            }
            case "spawn", "aparicion" -> {
                if (args.length != 3) return invalid(player);
                Integer team = parseTeam(args[2]);
                if (team == null) return invalid(player);
                arenaService.addSpawn(player, args[1], team);
            }
            case "clearspawns", "limpiarapariciones" -> {
                if (args.length != 3) return invalid(player);
                Integer team = parseTeam(args[2]);
                if (team == null) return invalid(player);
                arenaService.clearSpawns(player, args[1], team);
            }
            case "snapshot", "instantanea" -> {
                if (args.length != 2) return invalid(player);
                arenaService.captureSnapshot(player, args[1]);
            }
            case "configure", "configurar", "compatibility", "compatibilidad" -> {
                if (args.length != 4) return invalid(player);
                arenaService.configureCompatibility(player, args[1], args[2], args[3]);
            }
            case "enable", "habilitar" -> {
                if (args.length != 2) return invalid(player);
                arenaService.enable(player, args[1]);
            }
            case "disable", "deshabilitar" -> {
                if (args.length != 2) return invalid(player);
                arenaService.disable(player, args[1]);
            }
            case "reset", "restaurar" -> {
                if (args.length != 2) return invalid(player);
                arenaService.resetByAdmin(args[1]).whenComplete((ignored, exception) ->
                        plugin.getServer().getScheduler().runTask(plugin, () ->
                                player.sendMessage(plugin.message(exception == null
                                        ? "arena-reset-complete" : "arena-reset-failed"))));
            }
            case "list", "listar" -> {
                if (args.length != 1) return invalid(player);
                arenaService.list(player);
            }
            case "status", "estado" -> {
                if (args.length != 2) return invalid(player);
                arenaService.showStatus(player, args[1]);
            }
            default -> help(player);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender,
            Command command,
            String alias,
            String[] args
    ) {
        if (!(sender instanceof Player player) || !player.hasPermission("practice.admin.arena")) {
            return List.of();
        }
        if (args.length == 1) {
            return SUBCOMMANDS.stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 2 && !args[0].equalsIgnoreCase("create")
                && !args[0].equalsIgnoreCase("crear")) {
            return arenaService.getArenaIds().stream()
                    .filter(value -> value.startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 3 && (args[0].equalsIgnoreCase("configure")
                || args[0].equalsIgnoreCase("configurar")
                || args[0].equalsIgnoreCase("compatibility")
                || args[0].equalsIgnoreCase("compatibilidad"))) {
            return List.of("1v1", "2v2", "3v3", "ffa", "team_ffa", "todos", "*").stream()
                    .filter(value -> value.startsWith(args[2].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 4 && (args[0].equalsIgnoreCase("configure")
                || args[0].equalsIgnoreCase("configurar")
                || args[0].equalsIgnoreCase("compatibility")
                || args[0].equalsIgnoreCase("compatibilidad"))) {
            return plugin.getKitService().getEnabledIds().stream()
                    .filter(value -> value.startsWith(args[3].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 3 && (args[0].equalsIgnoreCase("spawn")
                || args[0].equalsIgnoreCase("aparicion")
                || args[0].equalsIgnoreCase("clearspawns")
                || args[0].equalsIgnoreCase("limpiarapariciones"))) {
            List<String> teams = new ArrayList<>();
            for (int team = 1; team <= 32; team++) {
                teams.add(Integer.toString(team));
            }
            return teams.stream().filter(value -> value.startsWith(args[2])).toList();
        }
        return List.of();
    }

    private Integer parseTeam(String value) {
        try {
            int team = Integer.parseInt(value);
            return team >= 1 && team <= 32 ? team : null;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private boolean invalid(Player player) {
        help(player);
        return true;
    }

    private void help(Player player) {
        player.sendMessage(plugin.message("arena-help"));
    }
}

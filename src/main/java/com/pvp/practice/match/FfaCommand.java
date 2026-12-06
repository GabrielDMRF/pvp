package com.pvp.practice.match;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.kit.KitService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;

public final class FfaCommand implements CommandExecutor, TabCompleter {
    private final PracticeTournamentPlugin plugin;
    private final KitService kitService;
    private final FfaService ffaService;
    private final TeamFfaService teamFfaService;

    public FfaCommand(
            PracticeTournamentPlugin plugin,
            KitService kitService,
            FfaService ffaService,
            TeamFfaService teamFfaService
    ) {
        this.plugin = plugin;
        this.kitService = kitService;
        this.ffaService = ffaService;
        this.teamFfaService = teamFfaService;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(plugin.message("players-only"));
            return true;
        }
        if (args.length == 1 && (args[0].equalsIgnoreCase("salir")
                || args[0].equalsIgnoreCase("leave"))) {
            if (teamFfaService.isInTeamFfa(player.getUniqueId())) {
                teamFfaService.leave(player);
            } else {
                ffaService.leave(player);
            }
            return true;
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("equipo")
                && (args[1].equalsIgnoreCase("entrar") || args[1].equalsIgnoreCase("join"))) {
            teamFfaService.join(player, args[2]);
            return true;
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("entrar")
                || args[0].equalsIgnoreCase("join"))) {
            ffaService.join(player, args[1]);
            return true;
        }
        player.sendMessage(plugin.message("ffa-help"));
        return true;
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
            return List.of("entrar", "salir", "equipo").stream()
                    .filter(value -> value.startsWith(prefix))
                    .toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("equipo")) {
            return List.of("entrar").stream()
                    .filter(value -> value.startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("equipo")
                && (args[1].equalsIgnoreCase("entrar") || args[1].equalsIgnoreCase("join"))) {
            String prefix = args[2].toLowerCase(Locale.ROOT);
            return kitService.getEnabledIds().stream()
                    .filter(kit -> kit.startsWith(prefix) && kitService.isCompatible(kit, "team_ffa"))
                    .toList();
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("entrar")
                || args[0].equalsIgnoreCase("join"))) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return kitService.getEnabledIds().stream()
                    .filter(kit -> kit.startsWith(prefix) && kitService.isCompatible(kit, "ffa"))
                    .toList();
        }
        return List.of();
    }
}

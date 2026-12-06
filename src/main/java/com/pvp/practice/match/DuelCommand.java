package com.pvp.practice.match;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.kit.KitService;
import com.pvp.practice.party.PartyService;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;

public final class DuelCommand implements CommandExecutor, TabCompleter {
    private final PracticeTournamentPlugin plugin;
    private final DuelService duelService;
    private final KitService kitService;

    public DuelCommand(PracticeTournamentPlugin plugin, DuelService duelService, KitService kitService) {
        this.plugin = plugin;
        this.duelService = duelService;
        this.kitService = kitService;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(plugin.message("players-only"));
            return true;
        }
        if (args.length >= 2 && (args[0].equalsIgnoreCase("grupo")
                || args[0].equalsIgnoreCase("group"))) {
            TeamDuelService teamDuelService = plugin.getTeamDuelService();
            if (args[1].equalsIgnoreCase("aceptar") || args[1].equalsIgnoreCase("accept")) {
                teamDuelService.accept(player);
                return true;
            }
            if (args[1].equalsIgnoreCase("rechazar") || args[1].equalsIgnoreCase("deny")) {
                teamDuelService.deny(player);
                return true;
            }
            if (args.length == 3) {
                Player target = Bukkit.getPlayerExact(args[1]);
                if (target == null) {
                    player.sendMessage(plugin.message("duel-player-unavailable"));
                    return true;
                }
                teamDuelService.challenge(player, target, args[2]);
                return true;
            }
            player.sendMessage(plugin.message("duel-help"));
            return true;
        }
        if (args.length == 1 && (args[0].equalsIgnoreCase("accept")
                || args[0].equalsIgnoreCase("aceptar"))) {
            duelService.accept(player);
            return true;
        }
        if (args.length == 1 && (args[0].equalsIgnoreCase("deny")
                || args[0].equalsIgnoreCase("rechazar"))) {
            duelService.deny(player);
            return true;
        }
        if (args.length != 2) {
            player.sendMessage(plugin.message("duel-help"));
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            player.sendMessage(plugin.message("duel-player-unavailable"));
            return true;
        }
        duelService.challenge(player, target, args[1].toLowerCase(Locale.ROOT));
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender,
            Command command,
            String alias,
            String[] args
    ) {
        if (!(sender instanceof Player player)) {
            return List.of();
        }
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            List<String> suggestions = Bukkit.getOnlinePlayers().stream()
                    .filter(target -> !target.equals(player))
                    .map(target -> target.getName())
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
            if ("grupo".startsWith(prefix)) suggestions = prepend(suggestions, "grupo");
            if ("accept".startsWith(prefix)) suggestions = prepend(suggestions, "accept");
            if ("aceptar".startsWith(prefix)) suggestions = prepend(suggestions, "aceptar");
            if ("deny".startsWith(prefix)) suggestions = prepend(suggestions, "deny");
            if ("rechazar".startsWith(prefix)) suggestions = prepend(suggestions, "rechazar");
            return suggestions;
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("grupo")
                || args[0].equalsIgnoreCase("group"))) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            List<String> suggestions = Bukkit.getOnlinePlayers().stream()
                    .filter(target -> !target.equals(player))
                    .filter(target -> plugin.getPartyService().isLeader(target.getUniqueId()))
                    .map(target -> target.getName())
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
            if ("aceptar".startsWith(prefix)) suggestions = prepend(suggestions, "aceptar");
            if ("rechazar".startsWith(prefix)) suggestions = prepend(suggestions, "rechazar");
            return suggestions;
        }
        if (args.length == 3 && (args[0].equalsIgnoreCase("grupo")
                || args[0].equalsIgnoreCase("group"))) {
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                return List.of();
            }
            PartyService.PartyView party = plugin.getPartyService().getParty(target.getUniqueId());
            PartyService.PartyView ownParty = plugin.getPartyService().getParty(player.getUniqueId());
            if (party == null || ownParty == null || party.members().size() != ownParty.members().size()
                    || party.members().size() < 2 || party.members().size() > 3) {
                return List.of();
            }
            String modeId = party.members().size() + "v" + party.members().size();
            String prefix = args[2].toLowerCase(Locale.ROOT);
            return kitService.getEnabledIds().stream()
                    .filter(id -> id.startsWith(prefix) && kitService.isCompatible(id, modeId))
                    .toList();
        }
        if (args.length == 2) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return kitService.getEnabledIds().stream()
                    .filter(id -> id.startsWith(prefix) && kitService.isCompatible(id, "1v1"))
                    .toList();
        }
        return List.of();
    }

    private List<String> prepend(List<String> values, String value) {
        java.util.ArrayList<String> result = new java.util.ArrayList<>(values);
        result.add(value);
        return List.copyOf(result);
    }
}

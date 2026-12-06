package com.pvp.practice;

import com.pvp.practice.command.SetSpawnCommand;
import com.pvp.practice.command.SpawnCommand;
import com.pvp.practice.command.StatsCommand;
import com.pvp.practice.command.LeaderboardCommand;
import com.pvp.practice.arena.ArenaCommand;
import com.pvp.practice.arena.ArenaProtectionListener;
import com.pvp.practice.arena.ArenaService;
import com.pvp.practice.api.AdminApiService;
import com.pvp.practice.database.DatabaseService;
import com.pvp.practice.friend.FriendCommand;
import com.pvp.practice.friend.FriendListener;
import com.pvp.practice.friend.FriendService;
import com.pvp.practice.listener.HotbarListener;
import com.pvp.practice.listener.PlayerLifecycleListener;
import com.pvp.practice.playerstate.PlayerStateManager;
import com.pvp.practice.party.PartyCommand;
import com.pvp.practice.party.PartyListener;
import com.pvp.practice.party.PartyService;
import com.pvp.practice.kit.KitService;
import com.pvp.practice.match.DuelCommand;
import com.pvp.practice.match.DuelListener;
import com.pvp.practice.match.DuelService;
import com.pvp.practice.match.FfaCommand;
import com.pvp.practice.match.FfaListener;
import com.pvp.practice.match.FfaService;
import com.pvp.practice.match.QueueCommand;
import com.pvp.practice.match.TeamDuelListener;
import com.pvp.practice.match.TeamDuelService;
import com.pvp.practice.match.TeamFfaListener;
import com.pvp.practice.match.TeamFfaService;
import com.pvp.practice.tournament.TournamentCommand;
import com.pvp.practice.tournament.TournamentService;
import com.pvp.practice.service.HotbarService;
import com.pvp.practice.service.HotbarMenuListener;
import com.pvp.practice.service.SpawnService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.logging.Level;

public final class PracticeTournamentPlugin extends JavaPlugin {
    private SpawnService spawnService;
    private HotbarService hotbarService;
    private DatabaseService databaseService;
    private PlayerStateManager playerStateManager;
    private PartyService partyService;
    private KitService kitService;
    private ArenaService arenaService;
    private DuelService duelService;
    private TeamDuelService teamDuelService;
    private FfaService ffaService;
    private TeamFfaService teamFfaService;
    private TournamentService tournamentService;
    private AdminApiService adminApiService;
    private FriendService friendService;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getConfig().options().copyDefaults(true);
        saveConfig();
        saveResource("hotbar.yml", false);
        saveResource("database.yml", false);
        saveResource("parties.yml", false);
        saveResource("kits.yml", false);
        saveResource("arenas.yml", false);

        try {
            databaseService = new DatabaseService(this);
            spawnService = new SpawnService(this);
            hotbarService = new HotbarService(this);
            playerStateManager = new PlayerStateManager(this, databaseService);
            partyService = new PartyService(this, databaseService);
            kitService = new KitService(this);
            arenaService = new ArenaService(this, databaseService);
            duelService = new DuelService(this, arenaService, kitService);
            teamDuelService = new TeamDuelService(
                    this, arenaService, kitService, partyService, duelService);
            ffaService = new FfaService(this, arenaService, kitService, duelService);
            teamFfaService = new TeamFfaService(
                    this, arenaService, kitService, partyService, duelService);
            tournamentService = new TournamentService(this, kitService, duelService);
            friendService = new FriendService(this, databaseService);
        } catch (IOException | RuntimeException exception) {
            getLogger().log(Level.SEVERE, "Could not initialize plugin storage", exception);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        registerCommand("setspawn", new SetSpawnCommand(this, spawnService));
        registerCommand("spawn", new SpawnCommand(this, spawnService));
        registerCommand("party", new PartyCommand(this, partyService));
        registerCommand("arena", new ArenaCommand(this, arenaService));
        registerCommand("duel", new DuelCommand(this, duelService, kitService));
        registerCommand("queue", new QueueCommand(this, duelService, kitService));
        registerCommand("top", new LeaderboardCommand(this, kitService));
        registerCommand("stats", new StatsCommand(this));
        registerCommand("friends", new FriendCommand(this, friendService));
        registerCommand("ffa", new FfaCommand(this, kitService, ffaService, teamFfaService));
        registerCommand("tournament", new TournamentCommand(this, tournamentService, kitService));

        getServer().getPluginManager().registerEvents(
                new PlayerLifecycleListener(
                        this, spawnService, hotbarService, playerStateManager, duelService, teamDuelService), this);
        getServer().getPluginManager().registerEvents(new HotbarListener(hotbarService), this);
        getServer().getPluginManager().registerEvents(
                new HotbarMenuListener(this, kitService, duelService), this);
        getServer().getPluginManager().registerEvents(new PartyListener(partyService), this);
        getServer().getPluginManager().registerEvents(new ArenaProtectionListener(arenaService), this);
        getServer().getPluginManager().registerEvents(new DuelListener(duelService), this);
        getServer().getPluginManager().registerEvents(new TeamDuelListener(teamDuelService), this);
        getServer().getPluginManager().registerEvents(new FriendListener(friendService), this);
        getServer().getPluginManager().registerEvents(new FfaListener(ffaService), this);
        getServer().getPluginManager().registerEvents(new TeamFfaListener(teamFfaService), this);

        databaseService.ready().whenComplete((ignored, exception) -> {
            if (exception != null) {
                getLogger().log(Level.SEVERE, "SQLite initialization failed; disabling plugin", exception);
                try {
                    getServer().getScheduler().runTask(this,
                            () -> getServer().getPluginManager().disablePlugin(this));
                } catch (RuntimeException schedulerException) {
                    getLogger().log(Level.SEVERE, "Could not schedule plugin disable after storage failure",
                            schedulerException);
                }
            } else {
                try {
                    getServer().getScheduler().runTask(this, () -> {
                        tournamentService.load();
                        arenaService.recover().whenComplete((recovered, recoveryException) -> {
                            if (recoveryException != null) {
                                getLogger().log(Level.SEVERE,
                                        "Arena recovery failed; affected arenas must remain unavailable",
                                        recoveryException);
                            } else {
                                getLogger().info("Arena recovery completed.");
                            }
                        });
                        if (getConfig().getBoolean("api.enabled", false)) {
                            try {
                                adminApiService = new AdminApiService(this);
                                adminApiService.start();
                            } catch (IOException | RuntimeException apiException) {
                                adminApiService = null;
                                getLogger().log(Level.SEVERE,
                                        "Admin API is enabled but could not be started; check api.* settings",
                                        apiException);
                            }
                        }
                        getLogger().info("PracticeTournament core enabled.");
                    });
                } catch (RuntimeException schedulerException) {
                    getLogger().log(Level.SEVERE,
                            "Could not schedule plugin startup after SQLite initialization",
                            schedulerException);
                }
            }
        });
    }

    @Override
    public void onDisable() {
        if (adminApiService != null) {
            adminApiService.close();
        }
        if (duelService != null) {
            duelService.close();
        }
        if (teamDuelService != null) {
            teamDuelService.close();
        }
        if (tournamentService != null) {
            tournamentService.close();
        }
        if (friendService != null) {
            friendService.close();
        }
        if (ffaService != null) {
            ffaService.close();
        }
        if (teamFfaService != null) {
            teamFfaService.close();
        }
        if (arenaService != null) {
            arenaService.close();
        }
        if (partyService != null) {
            partyService.close();
        }
        if (databaseService != null) {
            databaseService.close();
        }
    }

    private void registerCommand(String name, org.bukkit.command.CommandExecutor executor) {
        PluginCommand command = getCommand(name);
        if (command == null) {
            throw new IllegalStateException("Command /" + name + " is missing from plugin.yml");
        }
        command.setExecutor(executor);
        if (executor instanceof TabCompleter tabCompleter) {
            command.setTabCompleter(tabCompleter);
        }
    }

    public Component message(String path) {
        String prefix = getConfig().getString("messages.prefix", "");
        String message = getConfig().getString("messages." + path);
        if (message == null) {
            getLogger().warning("Missing message config path: messages." + path);
            message = path;
        }
        return LegacyComponentSerializer.legacyAmpersand().deserialize(prefix + message);
    }

    public KitService getKitService() {
        return kitService;
    }

    public PartyService getPartyService() {
        return partyService;
    }

    public PlayerStateManager getPlayerStateManager() {
        return playerStateManager;
    }

    public DatabaseService getDatabaseService() {
        return databaseService;
    }

    public FfaService getFfaService() {
        return ffaService;
    }

    public TeamDuelService getTeamDuelService() {
        return teamDuelService;
    }

    public TeamFfaService getTeamFfaService() {
        return teamFfaService;
    }

    public ArenaService getArenaService() {
        return arenaService;
    }

    public TournamentService getTournamentService() {
        return tournamentService;
    }

    public FriendService getFriendService() {
        return friendService;
    }
}

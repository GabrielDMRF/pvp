package com.pvp.practice.service;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.event.HotbarToolUseEvent;
import com.pvp.practice.kit.KitService;
import com.pvp.practice.match.DuelService;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class HotbarMenuListener implements Listener {
    private static final int MENU_SIZE = 54;

    private final PracticeTournamentPlugin plugin;
    private final KitService kitService;
    private final DuelService duelService;
    private final NamespacedKey kitActionKey;
    private final NamespacedKey menuActionKey;

    public HotbarMenuListener(
            PracticeTournamentPlugin plugin,
            KitService kitService,
            DuelService duelService
    ) {
        this.plugin = plugin;
        this.kitService = kitService;
        this.duelService = duelService;
        this.kitActionKey = new NamespacedKey(plugin, "queue_kit");
        this.menuActionKey = new NamespacedKey(plugin, "practice_menu_action");
    }

    @EventHandler
    public void onToolUse(HotbarToolUseEvent event) {
        Player player = event.getPlayer();
        switch (event.getToolId()) {
            case "mode_selector" -> openModeMenu(player);
            case "profile" -> openProfileMenu(player);
            case "leaderboards" -> plugin.getCommand("top").execute(player, "top", new String[0]);
            case "settings" -> openSettingsMenu(player);
            default -> plugin.getLogger().warning("No hotbar action is registered for tool '"
                    + event.getToolId() + "'");
        }
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        InventoryHolder holder = top.getHolder();
        if (!(holder instanceof QueueMenuHolder)
                && !(holder instanceof FfaMenuHolder)
                && !(holder instanceof ModeMenuHolder)
                && !(holder instanceof ProfileMenuHolder)
                && !(holder instanceof SettingsMenuHolder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() != top || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || !clicked.hasItemMeta()) {
            return;
        }
        if (holder instanceof QueueMenuHolder) {
            String kitId = clicked.getItemMeta().getPersistentDataContainer()
                    .get(kitActionKey, PersistentDataType.STRING);
            if (kitId != null) {
                player.closeInventory();
                duelService.joinQueue(player, kitId);
            }
            return;
        }
        if (holder instanceof FfaMenuHolder) {
            String kitId = clicked.getItemMeta().getPersistentDataContainer()
                    .get(kitActionKey, PersistentDataType.STRING);
            if (kitId != null) {
                player.closeInventory();
                plugin.getFfaService().join(player, kitId);
            }
            return;
        }
        String action = clicked.getItemMeta().getPersistentDataContainer()
                .get(menuActionKey, PersistentDataType.STRING);
        if (action == null) return;
        player.closeInventory();
        switch (action) {
            case "mode_1v1" -> openQueueMenu(player);
            case "mode_ffa" -> openFfaMenu(player);
            case "profile_stats" -> executeCommand(player, "stats");
            case "profile_friends" -> executeCommand(player, "friends", "lista");
            case "profile_leaderboard" -> executeCommand(player, "top", "1v1");
            case "settings_party_invites" -> togglePartyInvitations(player);
            default -> plugin.getLogger().warning("Unknown menu action '" + action + "'");
        }
    }

    @EventHandler
    public void onMenuDrag(InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (holder instanceof QueueMenuHolder
                || holder instanceof FfaMenuHolder
                || holder instanceof ModeMenuHolder
                || holder instanceof ProfileMenuHolder
                || holder instanceof SettingsMenuHolder) {
            event.setCancelled(true);
        }
    }

    private void openProfileMenu(Player player) {
        ProfileMenuHolder holder = new ProfileMenuHolder();
        Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("Perfil"));
        holder.setInventory(inventory);
        inventory.setItem(10, menuItem(Material.PLAYER_HEAD, "Mis estadísticas",
                "Consulta tus bajas, muertes, victorias y derrotas.", "profile_stats"));
        inventory.setItem(13, menuItem(Material.BOOK, "Lista de amistades",
                "Consulta quién está conectado.", "profile_friends"));
        inventory.setItem(16, menuItem(Material.GOLD_INGOT, "Clasificación 1v1",
                "Muestra los mejores resultados.", "profile_leaderboard"));
        player.openInventory(inventory);
    }

    private void openModeMenu(Player player) {
        ModeMenuHolder holder = new ModeMenuHolder();
        Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("Selecciona un modo"));
        holder.setInventory(inventory);
        inventory.setItem(11, menuItem(Material.IRON_SWORD, "Cola 1v1",
                "Busca un rival para un duelo individual.", "mode_1v1"));
        inventory.setItem(15, menuItem(Material.DIAMOND_SWORD, "Todos contra todos",
                "Entra a una sesión FFA con el kit elegido.", "mode_ffa"));
        player.openInventory(inventory);
    }

    private void openSettingsMenu(Player player) {
        SettingsMenuHolder holder = new SettingsMenuHolder();
        Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("Ajustes"));
        holder.setInventory(inventory);
        boolean enabled = plugin.getPartyService().isInvitationsEnabled(player.getUniqueId());
        inventory.setItem(13, menuItem(enabled ? Material.LIME_DYE : Material.GRAY_DYE,
                "Invitaciones de grupo: " + (enabled ? "activadas" : "bloqueadas"),
                "Pulsa para cambiar esta preferencia. Se guarda en tu perfil.",
                "settings_party_invites"));
        player.openInventory(inventory);
    }

    private ItemStack menuItem(Material material, String name, String description, String action) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(name));
        meta.lore(List.of(Component.text(description)));
        meta.getPersistentDataContainer().set(menuActionKey, PersistentDataType.STRING, action);
        item.setItemMeta(meta);
        return item;
    }

    private void executeCommand(Player player, String commandName, String... args) {
        org.bukkit.command.PluginCommand command = plugin.getCommand(commandName);
        if (command == null) {
            plugin.getLogger().severe("Required command is missing from plugin.yml: " + commandName);
            return;
        }
        command.execute(player, commandName, args);
    }

    private void togglePartyInvitations(Player player) {
        boolean enabled = plugin.getPartyService().isInvitationsEnabled(player.getUniqueId());
        plugin.getPartyService().setInvitationsEnabled(player, !enabled)
                .whenComplete((ignored, exception) -> {
                    try {
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            if (player.isOnline()) {
                                openSettingsMenu(player);
                            }
                        });
                    } catch (RuntimeException schedulerException) {
                        plugin.getLogger().severe("Could not reopen player settings after saving");
                        plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                "Could not schedule settings menu update", schedulerException);
                    }
                });
    }

    private void openQueueMenu(Player player) {
        QueueMenuHolder holder = new QueueMenuHolder();
        Inventory inventory = Bukkit.createInventory(holder, MENU_SIZE, Component.text("Cola 1v1"));
        holder.setInventory(inventory);

        ItemStack filler = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta fillerMeta = filler.getItemMeta();
        fillerMeta.displayName(Component.text(" "));
        filler.setItemMeta(fillerMeta);
        for (int slot = 0; slot < MENU_SIZE; slot++) {
            inventory.setItem(slot, filler);
        }

        List<String> kits = new ArrayList<>(kitService.getEnabledIds());
        kits.sort(Comparator.naturalOrder());
        int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25,
                28, 29, 30, 31, 32, 33, 34, 37, 38, 39, 40, 41, 42, 43};
        int slotIndex = 0;
        for (String kitId : kits) {
            if (!kitService.isCompatible(kitId, "1v1")) {
                continue;
            }
            if (slotIndex >= slots.length) {
                plugin.getLogger().warning("Not all compatible kits fit in the hotbar queue menu");
                break;
            }
            ItemStack choice = new ItemStack(Material.IRON_SWORD);
            ItemMeta choiceMeta = choice.getItemMeta();
            choiceMeta.displayName(Component.text(kitId));
            choiceMeta.lore(List.of(Component.text("Pulsa para buscar un rival")));
            choiceMeta.getPersistentDataContainer()
                    .set(kitActionKey, PersistentDataType.STRING, kitId);
            choice.setItemMeta(choiceMeta);
            inventory.setItem(slots[slotIndex++], choice);
        }
        if (slotIndex == 0) {
            player.sendMessage(plugin.message("duel-no-compatible-kits"));
            return;
        }
        player.openInventory(inventory);
    }

    private void openFfaMenu(Player player) {
        FfaMenuHolder holder = new FfaMenuHolder();
        Inventory inventory = Bukkit.createInventory(holder, MENU_SIZE, Component.text("Kits FFA"));
        holder.setInventory(inventory);
        fillMenu(inventory);

        List<String> kits = new ArrayList<>(kitService.getEnabledIds());
        kits.sort(Comparator.naturalOrder());
        int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25,
                28, 29, 30, 31, 32, 33, 34, 37, 38, 39, 40, 41, 42, 43};
        int slotIndex = 0;
        for (String kitId : kits) {
            if (!kitService.isCompatible(kitId, "ffa")) {
                continue;
            }
            if (slotIndex >= slots.length) {
                plugin.getLogger().warning("Not all FFA-compatible kits fit in the hotbar menu");
                break;
            }
            ItemStack choice = new ItemStack(Material.DIAMOND_SWORD);
            ItemMeta choiceMeta = choice.getItemMeta();
            choiceMeta.displayName(Component.text(kitId));
            choiceMeta.lore(List.of(Component.text("Pulsa para entrar en FFA")));
            choiceMeta.getPersistentDataContainer()
                    .set(kitActionKey, PersistentDataType.STRING, kitId);
            choice.setItemMeta(choiceMeta);
            inventory.setItem(slots[slotIndex++], choice);
        }
        if (slotIndex == 0) {
            player.sendMessage(plugin.message("ffa-invalid-kit"));
            return;
        }
        player.openInventory(inventory);
    }

    private void fillMenu(Inventory inventory) {
        ItemStack filler = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta fillerMeta = filler.getItemMeta();
        fillerMeta.displayName(Component.text(" "));
        filler.setItemMeta(fillerMeta);
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private static final class QueueMenuHolder implements InventoryHolder {
        private Inventory inventory;

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final class FfaMenuHolder implements InventoryHolder {
        private Inventory inventory;

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final class ModeMenuHolder implements InventoryHolder {
        private Inventory inventory;

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final class ProfileMenuHolder implements InventoryHolder {
        private Inventory inventory;

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final class SettingsMenuHolder implements InventoryHolder {
        private Inventory inventory;

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}

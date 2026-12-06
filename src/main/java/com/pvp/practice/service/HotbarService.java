package com.pvp.practice.service;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.event.HotbarToolUseEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class HotbarService {
    private final PracticeTournamentPlugin plugin;
    private final NamespacedKey toolKey;
    private final List<HotbarItem> configuredItems;
    private final LegacyComponentSerializer legacy = LegacyComponentSerializer.legacyAmpersand();

    public HotbarService(PracticeTournamentPlugin plugin) {
        this.plugin = plugin;
        this.toolKey = new NamespacedKey(plugin, "hotbar_tool");
        File file = new File(plugin.getDataFolder(), "hotbar.yml");
        YamlConfiguration config = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection items = config.getConfigurationSection("items");
        if (items == null) {
            plugin.getLogger().severe("Missing hotbar.yml section: items");
            this.configuredItems = List.of();
        } else {
            this.configuredItems = List.copyOf(readItems(items));
        }
    }

    public void apply(Player player) {
        PlayerInventory inventory = player.getInventory();
        Set<Integer> targetSlots = new HashSet<>();
        for (HotbarItem hotbarItem : configuredItems) {
            targetSlots.add(hotbarItem.slot());
        }
        int itemsToPreserve = 0;
        int availableStorageSlots = 0;
        for (int slot = 0; slot < inventory.getStorageContents().length; slot++) {
            ItemStack current = inventory.getItem(slot);
            if (targetSlots.contains(slot)) {
                if (!isEmpty(current) && !isHotbarTool(current)) {
                    itemsToPreserve++;
                }
            } else if (isEmpty(current) || isHotbarTool(current)) {
                availableStorageSlots++;
            }
        }
        if (availableStorageSlots < itemsToPreserve) {
            player.sendMessage(plugin.message("hotbar-no-space"));
            plugin.getLogger().warning("Skipped hotbar refresh for " + player.getUniqueId()
                    + " (" + player.getName() + "): not enough free inventory slots to preserve existing items");
            return;
        }

        for (int slot = 0; slot < inventory.getStorageContents().length; slot++) {
            if (isHotbarTool(inventory.getItem(slot))) {
                inventory.setItem(slot, null);
            }
        }

        for (HotbarItem hotbarItem : configuredItems) {
            int slot = hotbarItem.slot();
            ItemStack existing = inventory.getItem(slot);
            if (!isEmpty(existing)) {
                int freeSlot = findFreeStorageSlot(inventory, targetSlots);
                if (freeSlot < 0) {
                    throw new IllegalStateException("Hotbar capacity validation disagreed with inventory state");
                }
                inventory.setItem(freeSlot, existing);
            }
            inventory.setItem(slot, createItem(hotbarItem.id(), hotbarItem.material(), hotbarItem.section()));
        }
    }

    private List<HotbarItem> readItems(ConfigurationSection items) {
        List<HotbarItem> result = new java.util.ArrayList<>();
        Set<Integer> usedSlots = new HashSet<>();
        for (String id : items.getKeys(false)) {
            ConfigurationSection section = items.getConfigurationSection(id);
            if (section == null) {
                plugin.getLogger().severe("Invalid hotbar item section: items." + id);
                continue;
            }
            int slot = section.getInt("slot", -1);
            if (slot < 0 || slot > 8 || !usedSlots.add(slot)) {
                plugin.getLogger().severe("Invalid or duplicate hotbar slot at items." + id + ".slot: " + slot);
                continue;
            }
            Material material = Material.matchMaterial(section.getString("material", ""));
            if (material == null || material.isAir()) {
                plugin.getLogger().severe("Invalid material at hotbar.yml items." + id + ".material");
                continue;
            }
            result.add(new HotbarItem(id, slot, material, section));
        }
        return result;
    }

    public boolean isHotbarTool(ItemStack item) {
        if (item == null || !item.hasItemMeta()) {
            return false;
        }
        return item.getItemMeta().getPersistentDataContainer().has(toolKey, PersistentDataType.STRING);
    }

    public void handleInteraction(PlayerInteractEvent event) {
        if (event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) {
            return;
        }
        ItemStack item = event.getItem();
        if (!isHotbarTool(item)) {
            return;
        }

        String id = item.getItemMeta().getPersistentDataContainer().get(toolKey, PersistentDataType.STRING);
        if (id == null) {
            return;
        }

        event.setCancelled(true);
        plugin.getServer().getPluginManager().callEvent(new HotbarToolUseEvent(event.getPlayer(), id, event));
    }

    private ItemStack createItem(String id, Material material, ConfigurationSection section) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(legacy.deserialize(section.getString("name", id)));

        List<Component> lore = new java.util.ArrayList<>();
        for (String line : section.getStringList("lore")) {
            lore.add(legacy.deserialize(line));
        }
        if (!lore.isEmpty()) {
            meta.lore(lore);
        }
        meta.getPersistentDataContainer().set(toolKey, PersistentDataType.STRING, id);
        item.setItemMeta(meta);
        return item;
    }

    private int findFreeStorageSlot(PlayerInventory inventory, Set<Integer> targetSlots) {
        for (int slot = 0; slot < inventory.getStorageContents().length; slot++) {
            if (!targetSlots.contains(slot) && isEmpty(inventory.getItem(slot))) {
                return slot;
            }
        }
        return -1;
    }

    private boolean isEmpty(ItemStack item) {
        return item == null || item.getType().isAir();
    }

    private record HotbarItem(String id, int slot, Material material, ConfigurationSection section) {
    }
}

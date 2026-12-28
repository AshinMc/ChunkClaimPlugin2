package org.ashin.chunkClaimPlugin2.listeners;

import org.ashin.chunkClaimPlugin2.gui.SettingsGUI;
import org.ashin.chunkClaimPlugin2.managers.ChunkManager;
import org.ashin.chunkClaimPlugin2.managers.MessageManager;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;

public class SettingsGUIListener implements Listener {
    private final JavaPlugin plugin;
    private final ChunkManager chunkManager;
    private final MessageManager messages;
    private final org.ashin.chunkClaimPlugin2.economy.EconomyManager economyManager;
    private final org.ashin.chunkClaimPlugin2.input.TextInputService textInputService;
    private final SettingsGUI gui;

    public SettingsGUIListener(JavaPlugin plugin, ChunkManager chunkManager, MessageManager messages,
                               org.ashin.chunkClaimPlugin2.economy.EconomyManager economyManager) {
        this(plugin, chunkManager, messages, economyManager, new org.ashin.chunkClaimPlugin2.input.TextInputService());
    }

    public SettingsGUIListener(JavaPlugin plugin, ChunkManager chunkManager, MessageManager messages,
                               org.ashin.chunkClaimPlugin2.economy.EconomyManager economyManager,
                               org.ashin.chunkClaimPlugin2.input.TextInputService textInputService) {
        this.plugin = plugin;
        this.chunkManager = chunkManager;
        this.messages = messages;
        this.economyManager = economyManager;
        this.textInputService = textInputService;
        this.gui = new SettingsGUI(plugin, chunkManager, messages, economyManager);
    }

    public SettingsGUIListener(JavaPlugin plugin, ChunkManager chunkManager, MessageManager messages) {
        this(plugin, chunkManager, messages, null, new org.ashin.chunkClaimPlugin2.input.TextInputService());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player)) return;
        var top = event.getView().getTopInventory();
        var holder = top != null ? top.getHolder() : null;
        if (!(holder instanceof SettingsGUI.SettingsHolder)) return;
        if (top == null) return;
        boolean affectsTop = event.getRawSlots().stream().anyMatch(slot -> slot < top.getSize());
        if (affectsTop) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player)) return;
        Player player = (Player) event.getWhoClicked();
        var top = event.getView().getTopInventory();
        var holder = top != null ? top.getHolder() : null;
        if (!(holder instanceof SettingsGUI.SettingsHolder)) return;

        // Only handle clicks in the top inventory (our GUI), not the player's inventory
        if (event.getClickedInventory() == null || event.getClickedInventory() != top) {
            event.setCancelled(true); // prevent moving items between invs while GUI is open
            return;
        }
        event.setCancelled(true);

        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || clicked.getType() == Material.AIR || !clicked.hasItemMeta() || !clicked.getItemMeta().hasDisplayName()) return;
        String name = ChatColor.stripColor(clicked.getItemMeta().getDisplayName());

        SettingsGUI.SettingsHolder sh = (SettingsGUI.SettingsHolder) holder;
        switch (sh.view) {
            case HOME: handleHome(player, clicked, name); break;
            case CLAIMS: handleClaims(player, clicked, name); break;
            case VISUALIZE: handleVisualize(player, clicked, name); break;
            case DELETE: handleDelete(player, clicked, name); break;
            case LANGUAGE: handleLanguage(player, clicked, name); break;
            case PARTICLE: handleParticle(player, clicked, name); break;
            case TRUST: handleTrust(player, clicked, name, sh); break;
            case TRANSFER: handleTransfer(player, clicked, name, sh); break;
            case CLAIM_SETTINGS: handleClaimSettings(player, clicked, name, sh); break;
            default: break;
        }
    }

    private void handleHome(Player player, ItemStack clicked, String name) {
        String nClaims = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-claims"));
        String nVis = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-visualize"));
        String nDel = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-delete"));
        String nLang = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-language"));
        String nPart = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-particle"));
        if (clicked.getType() == Material.EMERALD_BLOCK) {
            handleClaimHereButton(player);
            return;
        }
        if (name.equals(nClaims)) gui.openClaims(player);
        else if (name.equals(nVis)) gui.openVisualize(player);
        else if (name.equals(nDel)) gui.openDelete(player);
        else if (name.equals(nLang)) gui.openLanguage(player);
        else if (name.equals(nPart)) gui.openParticle(player);
    }

    private void handleClaimHereButton(Player player) {
        player.closeInventory();
        if (!player.hasPermission("ccp.claim")) {
            player.sendMessage(ChatColor.RED + "You do not have permission to claim chunks.");
            return;
        }
        org.bukkit.Chunk chunk = player.getLocation().getChunk();
        java.util.UUID existingOwner = chunkManager.getChunkOwner(chunk);
        if (existingOwner != null) {
            if (existingOwner.equals(player.getUniqueId())) {
                player.sendMessage(messages.getFor(player.getUniqueId(), "chunk-already-claimed-self"));
            } else {
                player.sendMessage(messages.getFor(player.getUniqueId(), "chunk-already-claimed-other"));
            }
            return;
        }
        if (chunkManager.isWorldDisabled(chunk.getWorld())) {
            player.sendMessage(ChatColor.RED + "Chunk claiming is disabled in this world.");
            return;
        }
        int defaultMax = plugin.getConfig().getInt("max-claims-per-player", 10);
        int maxClaims = chunkManager.getPlayerLimit(player.getUniqueId(), defaultMax);
        int currentCount = chunkManager.getPlayerChunkCount(player.getUniqueId());
        if (maxClaims > 0 && currentCount >= maxClaims) {
            player.sendMessage(messages.getFor(player.getUniqueId(), "max-claims-reached",
                    "max", String.valueOf(maxClaims)));
            return;
        }
        if (!chunkManager.worldGuardHandler.canClaimChunk(chunk, player)) {
            player.sendMessage(messages.getFor(player.getUniqueId(), "worldguard-deny"));
            return;
        }
        int paidOwned = chunkManager.getPlayerPaidChunkCount(player.getUniqueId());
        double cost = (economyManager != null) ? economyManager.getClaimCost(currentCount, paidOwned) : 0.0;
        if (cost > 0.0 && !economyManager.getProvider().has(player, cost)) {
            player.sendMessage(messages.getFor(player.getUniqueId(), "claim-insufficient-funds",
                    "cost", economyManager.getProvider().format(cost)));
            return;
        }

        String defaultName = chunkManager.generateDefaultClaimName(player.getUniqueId());
        String costLabel = (cost <= 0.0 || economyManager == null) ? "Free" : economyManager.getProvider().format(cost);
        String confirmText = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-confirm"));
        String cancelText = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-cancel"));

        boolean openedDialog = textInputService.promptText(
                plugin,
                player,
                "Claim Chunk",
                "Enter a name for this chunk (Cost: " + costLabel + ")",
                "Claim Name",
                defaultName,
                ChunkManager.MAX_CLAIM_NAME_LENGTH,
                confirmText,
                cancelText,
                submittedName -> finalizeGuiClaim(player, chunk, submittedName)
        );
        if (!openedDialog) {
            player.sendMessage(messages.getFor(player.getUniqueId(), "claim-name-prompt",
                    "name", defaultName, "cost", costLabel));
        }
    }

    private void finalizeGuiClaim(Player player, org.bukkit.Chunk chunk, String rawName) {
        String claimName = rawName != null ? rawName.trim() : "";
        if (claimName.equalsIgnoreCase("cancel")) {
            player.sendMessage(messages.getFor(player.getUniqueId(), "claim-name-cancel"));
            return;
        }
        if (claimName.isEmpty()) {
            claimName = chunkManager.generateDefaultClaimName(player.getUniqueId());
        }
        if (!ChunkManager.isValidClaimName(claimName)) {
            player.sendMessage(ChatColor.RED + "Invalid claim name. Use 1-" + ChunkManager.MAX_CLAIM_NAME_LENGTH + " characters (letters, numbers, '_', or '-').");
            return;
        }
        if (chunkManager.hasClaimName(player.getUniqueId(), claimName)) {
            player.sendMessage(messages.getFor(player.getUniqueId(), "chunk-name-exists", "name", claimName));
            return;
        }
        if (chunkManager.getChunkOwner(chunk) != null) {
            player.sendMessage(messages.getFor(player.getUniqueId(), "chunk-already-claimed-other"));
            return;
        }
        int currentCount = chunkManager.getPlayerChunkCount(player.getUniqueId());
        int defaultMax = plugin.getConfig().getInt("max-claims-per-player", 10);
        int maxClaims = chunkManager.getPlayerLimit(player.getUniqueId(), defaultMax);
        if (maxClaims > 0 && currentCount >= maxClaims) {
            player.sendMessage(messages.getFor(player.getUniqueId(), "max-claims-reached",
                    "max", String.valueOf(maxClaims)));
            return;
        }
        int paidOwned = chunkManager.getPlayerPaidChunkCount(player.getUniqueId());
        double cost = (economyManager != null) ? economyManager.getClaimCost(currentCount, paidOwned) : 0.0;
        boolean paid = false;
        if (cost > 0.0) {
            if (!economyManager.getProvider().has(player, cost)) {
                player.sendMessage(messages.getFor(player.getUniqueId(), "claim-insufficient-funds",
                        "cost", economyManager.getProvider().format(cost)));
                return;
            }
            paid = economyManager.getProvider().withdraw(player, cost);
            if (!paid) {
                player.sendMessage(messages.getFor(player.getUniqueId(), "claim-payment-failed"));
                return;
            }
        }
        if (chunkManager.claimChunk(player, chunk, claimName)) {
            chunkManager.setChunkPaidCost(chunk, cost);
            chunkManager.saveData();
            if (messages.isMessageEnabled("claim-success")) {
                player.sendMessage(messages.getFor(player.getUniqueId(), "chunk-claim-success", "name", claimName));
            }
            if (cost > 0.0 && economyManager != null) {
                player.sendMessage(messages.getFor(player.getUniqueId(), "claim-cost-notice",
                        "cost", economyManager.getProvider().format(cost)));
            }
            for (String cmd : plugin.getConfig().getStringList("event-commands.claim-success")) {
                String stripped = cmd.startsWith("/") ? cmd.substring(1) : cmd;
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                        stripped.replace("%player%", player.getName()).replace("%claim%", claimName));
            }
        } else {
            if (paid) {
                economyManager.getProvider().deposit(player, cost);
            }
            player.sendMessage(messages.getFor(player.getUniqueId(), "chunk-claim-fail"));
            for (String cmd : plugin.getConfig().getStringList("event-commands.claim-fail")) {
                String stripped = cmd.startsWith("/") ? cmd.substring(1) : cmd;
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                        stripped.replace("%player%", player.getName()).replace("%claim%", claimName));
            }
        }
    }

    private void handleClaims(Player player, ItemStack clicked, String name) {
        if (clicked.getType() == Material.ARROW) { gui.openHome(player); return; }
        // name is the claim group name
        if (chunkManager.hasClaimName(player.getUniqueId(), name)) {
            gui.openClaimDetails(player, name);
        }
    }

    private void handleVisualize(Player player, ItemStack clicked, String name) {
        if (clicked.getType() == Material.ARROW) { gui.openHome(player); return; }
        // Visualize by claim name
        player.performCommand("visualizechunk " + name);
    }

    private void handleDelete(Player player, ItemStack clicked, String name) {
        if (clicked.getType() == Material.ARROW) { gui.openHome(player); return; }
        // name is the claim group name
        if (chunkManager.hasClaimName(player.getUniqueId(), name)) {
            gui.openDeleteConfirm(player, name);
        }
    }

    private void handleLanguage(Player player, ItemStack clicked, String name) {
        if (clicked.getType() == Material.ARROW) { gui.openHome(player); return; }
        // name is the locale like en_US
        String loc = name;
        if (messages.isLocaleAvailable(loc)) {
            messages.setPlayerLocale(player.getUniqueId(), loc);
            player.sendMessage(messages.getFor(player.getUniqueId(), "lang-set", "locale", loc));
            gui.openLanguage(player);
        }
    }

    private void handleParticle(Player player, ItemStack clicked, String name) {
        if (clicked.getType() == Material.ARROW) { gui.openHome(player); return; }
        // Reset to server default
        String resetLabel = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-particle-reset"));
        if (name.equals(resetLabel)) {
            messages.setPlayerParticle(player.getUniqueId(), null);
            player.sendMessage(messages.getFor(player.getUniqueId(), "particle-reset"));
            gui.openParticle(player);
            return;
        }
        // Validate cross-version particle name (handles DUST/REDSTONE aliasing)
        if (org.ashin.chunkClaimPlugin2.gui.AdminSettingsGUI.isValidParticleName(name)) {
            messages.setPlayerParticle(player.getUniqueId(), name);
            player.sendMessage(messages.getFor(player.getUniqueId(), "particle-set", "particle", name));
            gui.openParticle(player);
        }
    }

    private void handleTrust(Player player, ItemStack clicked, String name, SettingsGUI.SettingsHolder sh) {
        if (clicked.getType() == Material.ARROW) {
            // Back to claim details
            if (sh.claimName != null) gui.openClaimDetails(player, sh.claimName);
            else gui.openHome(player);
            return;
        }
        if (clicked.getType() != Material.PLAYER_HEAD || sh.claimName == null) return;
        // Toggle trust for this player
        Player target = Bukkit.getPlayerExact(name);
        if (target == null) return;
        boolean currentlyTrusted = chunkManager.isTrusted(player.getUniqueId(), sh.claimName, target.getUniqueId());
        chunkManager.setTrusted(player.getUniqueId(), sh.claimName, target.getUniqueId(), !currentlyTrusted);
        chunkManager.saveData();
        if (!currentlyTrusted) {
            player.sendMessage(messages.getFor(player.getUniqueId(), "trust-added", "player", target.getName(), "name", sh.claimName));
        } else {
            player.sendMessage(messages.getFor(player.getUniqueId(), "trust-removed", "player", target.getName(), "name", sh.claimName));
        }
        // Refresh the trust GUI
        gui.openTrust(player, sh.claimName);
    }

    private void handleTransfer(Player player, ItemStack clicked, String name, SettingsGUI.SettingsHolder sh) {
        if (clicked.getType() == Material.ARROW) {
            if (sh.claimName != null) gui.openClaimDetails(player, sh.claimName);
            else gui.openHome(player);
            return;
        }
        if (clicked.getType() != Material.PLAYER_HEAD || sh.claimName == null) return;
        // Open confirmation screen for this player
        Player target = Bukkit.getPlayerExact(name);
        if (target != null) {
            gui.openTransferConfirm(player, sh.claimName, target);
        }
    }

    private void handleClaimSettings(Player player, ItemStack clicked, String name, SettingsGUI.SettingsHolder sh) {
        if (clicked.getType() == Material.ARROW) {
            if (sh.claimName != null) gui.openClaimDetails(player, sh.claimName);
            else gui.openHome(player);
            return;
        }
        if (sh.claimName == null) return;

        // Map display material back to flag key
        String flagKey = switch (clicked.getType()) {
            case SNOW_BLOCK -> org.ashin.chunkClaimPlugin2.managers.ChunkManager.FLAG_MOB_GRIEFING;
            case SPAWNER    -> org.ashin.chunkClaimPlugin2.managers.ChunkManager.FLAG_MOB_SPAWNING;
            case IRON_BARS  -> org.ashin.chunkClaimPlugin2.managers.ChunkManager.FLAG_MOB_ENTRY;
            case COW_SPAWN_EGG -> org.ashin.chunkClaimPlugin2.managers.ChunkManager.FLAG_MOB_PROTECTION;
            case TNT        -> org.ashin.chunkClaimPlugin2.managers.ChunkManager.FLAG_EXPLOSIONS;
            case IRON_SWORD -> org.ashin.chunkClaimPlugin2.managers.ChunkManager.FLAG_PVP;
            case FLINT_AND_STEEL -> org.ashin.chunkClaimPlugin2.managers.ChunkManager.FLAG_FIRE_SPREAD;
            case OAK_SIGN   -> org.ashin.chunkClaimPlugin2.managers.ChunkManager.FLAG_GREETING_TITLE;
            case CHEST      -> org.ashin.chunkClaimPlugin2.managers.ChunkManager.FLAG_INTERACT_CHEST;
            case FURNACE    -> org.ashin.chunkClaimPlugin2.managers.ChunkManager.FLAG_INTERACT_FURNACE;
            case STONECUTTER -> org.ashin.chunkClaimPlugin2.managers.ChunkManager.FLAG_INTERACT_STONECUTTER;
            case OAK_DOOR   -> org.ashin.chunkClaimPlugin2.managers.ChunkManager.FLAG_INTERACT_DOOR;
            case REDSTONE   -> org.ashin.chunkClaimPlugin2.managers.ChunkManager.FLAG_INTERACT_REDSTONE;
            case EMERALD    -> org.ashin.chunkClaimPlugin2.managers.ChunkManager.FLAG_INTERACT_VILLAGERS;
            default -> null;
        };
        if (flagKey == null) return;

        // Check permission for flag toggle
        if (!player.hasPermission("ccp.flag.*") && !player.hasPermission("ccp.flag." + flagKey)) {
            player.sendMessage(messages.getFor(player.getUniqueId(), "flag-no-permission"));
            return;
        }

        boolean current = chunkManager.getClaimFlag(player.getUniqueId(), sh.claimName, flagKey);
        chunkManager.setClaimFlag(player.getUniqueId(), sh.claimName, flagKey, !current);
        chunkManager.saveData();

        String flagLabel = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-flag-" + flagKey));
        String state = !current
            ? ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-flag-enabled"))
            : ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-flag-disabled"));
        player.sendMessage(messages.getFor(player.getUniqueId(), "flag-toggled",
            "flag", flagLabel, "state", state, "name", sh.claimName));

        // Refresh
        gui.openClaimSettings(player, sh.claimName);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDetailsClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player)) return;
        Player player = (Player) event.getWhoClicked();
        var top = event.getView().getTopInventory();
        var holder = top != null ? top.getHolder() : null;
        if (!(holder instanceof SettingsGUI.SettingsHolder)) return;
        SettingsGUI.SettingsHolder sh = (SettingsGUI.SettingsHolder) holder;
        boolean isDetails = sh.view == SettingsGUI.View.CLAIM_DETAILS;
        boolean isDelConf = sh.view == SettingsGUI.View.DELETE_CONFIRM;
        boolean isTransfConf = sh.view == SettingsGUI.View.TRANSFER_CONFIRM;
        if (!isDetails && !isDelConf && !isTransfConf) return;

        // Always cancel any click when in details/confirm menus (even empty slots)
        event.setCancelled(true);

        // If it's not our top inventory, no further action
        if (event.getClickedInventory() == null || event.getClickedInventory() != top) {
            return;
        }

        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || clicked.getType() == Material.AIR || !clicked.hasItemMeta() || !clicked.getItemMeta().hasDisplayName()) return;
        String name = ChatColor.stripColor(clicked.getItemMeta().getDisplayName());

        if (isDetails) {
            // Back
            if (clicked.getType() == Material.ARROW) { gui.openClaims(player); return; }
            String claimName = sh.claimName;
            if (claimName == null) {
                ItemStack info = top.getItem(11);
                if (info != null && info.hasItemMeta() && info.getItemMeta().hasDisplayName()) {
                    claimName = ChatColor.stripColor(info.getItemMeta().getDisplayName());
                }
            }
            if (claimName == null) return;
            
            String renameLabel = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-rename"));
            if (name.equals(renameLabel) && clicked.getType() == Material.NAME_TAG) {
                player.closeInventory();
                String confirmText = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-confirm"));
                String cancelText = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-cancel"));
                final String targetClaim = claimName;
                boolean openedDialog = textInputService.promptText(
                        plugin, player,
                        "Rename Claim",
                        "Enter a new name for '" + targetClaim + "'",
                        "New Name",
                        targetClaim,
                        ChunkManager.MAX_CLAIM_NAME_LENGTH,
                        confirmText, cancelText,
                        newName -> {
                            if (newName == null || newName.isBlank() || newName.equalsIgnoreCase("cancel")) {
                                player.sendMessage(messages.getFor(player.getUniqueId(), "rename-cancel"));
                                return;
                            }
                            if (!ChunkManager.isValidClaimName(newName)) {
                                player.sendMessage(ChatColor.RED + "Invalid claim name. Use 1-" + ChunkManager.MAX_CLAIM_NAME_LENGTH + " characters (letters, numbers, '_', or '-').");
                                return;
                            }
                            String canonicalOld = chunkManager.resolveCanonicalClaimName(player.getUniqueId(), targetClaim);
                            if (chunkManager.renameClaim(player.getUniqueId(), canonicalOld, newName)) {
                                chunkManager.saveData();
                                player.sendMessage(messages.getFor(player.getUniqueId(), "rename-success", "name", newName));
                            } else {
                                player.sendMessage(messages.getFor(player.getUniqueId(), "chunk-name-exists", "name", newName));
                            }
                        }
                );
                if (!openedDialog) {
                    player.sendMessage(messages.getFor(player.getUniqueId(), "rename-prompt", "name", targetClaim));
                }
                return;
            }

            // Teleport
            String telep = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-teleport"));
            String trustLabel = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-trust"));
            String settingsLabel = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-claim-settings"));
            if (name.equals(trustLabel) && clicked.getType() == Material.PLAYER_HEAD) {
                gui.openTrust(player, claimName);
                return;
            }
            if (name.equals(settingsLabel) && clicked.getType() == Material.REDSTONE_TORCH) {
                gui.openClaimSettings(player, claimName);
                return;
            }
            // Sell claim button
            if (clicked.getType() == Material.EMERALD && economyManager != null && economyManager.isEconomyEnabled()) {
                player.closeInventory();
                String confirmText = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-confirm"));
                String cancelText = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-cancel"));
                final String targetClaim = claimName;
                boolean openedDialog = textInputService.promptText(
                        plugin, player,
                        "Sell Claim",
                        "Enter sale price for '" + targetClaim + "' (0 to cancel listing)",
                        "Price",
                        "",
                        16,
                        confirmText, cancelText,
                        input -> {
                            String canonical = chunkManager.resolveCanonicalClaimName(player.getUniqueId(), targetClaim);
                            String trimmed = input != null ? input.trim() : "";
                            if (trimmed.isEmpty() || trimmed.equalsIgnoreCase("cancel") || trimmed.equalsIgnoreCase("off") || trimmed.equals("0")) {
                                chunkManager.setClaimPrice(player.getUniqueId(), canonical, null);
                                chunkManager.saveData();
                                player.sendMessage(messages.getFor(player.getUniqueId(), "claim-sale-cancelled", "name", canonical));
                                return;
                            }
                            try {
                                double price = Double.parseDouble(trimmed);
                                if (!Double.isFinite(price)) {
                                    player.sendMessage(ChatColor.RED + "Price must be a finite number greater than zero.");
                                    return;
                                }
                                if (price <= 0.0) {
                                    chunkManager.setClaimPrice(player.getUniqueId(), canonical, null);
                                    chunkManager.saveData();
                                    player.sendMessage(messages.getFor(player.getUniqueId(), "claim-sale-cancelled", "name", canonical));
                                    return;
                                }
                                chunkManager.setClaimPrice(player.getUniqueId(), canonical, price);
                                chunkManager.saveData();
                                player.sendMessage(messages.getFor(player.getUniqueId(), "claim-listed-for-sale",
                                        "name", canonical, "price", economyManager.getProvider().format(price)));
                            } catch (NumberFormatException e) {
                                player.sendMessage(ChatColor.RED + "Invalid number format for price.");
                            }
                        }
                );
                if (!openedDialog) {
                    player.sendMessage(messages.getFor(player.getUniqueId(), "sell-prompt", "name", targetClaim));
                }
                return;
            }
            // Transfer ownership button
            String transferLabel = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-transfer"));
            if (name.equals(transferLabel) && clicked.getType() == Material.ENDER_EYE) {
                gui.openTransfer(player, claimName);
                return;
            }
            if (name.equals(telep)) {
                if (!(player.isOp() || player.hasPermission("ccp.teleport") || player.hasPermission("chunkclaim.teleport"))) {
                    player.sendMessage(messages.getFor(player.getUniqueId(), "teleport-no-permission"));
                    return;
                }
                player.closeInventory();
                player.performCommand("chunktp " + claimName);
            }
            return;
        }

        if (isDelConf) {
            String confirm = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-confirm"));
            String cancel = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-cancel"));
            if (name.equals(cancel)) { gui.openDelete(player); return; }

            if (name.equals(confirm)) {
                String rawClaimName = sh.claimName;
                if (rawClaimName == null) {
                    ItemStack info = top.getItem(13);
                    if (info != null && info.hasItemMeta() && info.getItemMeta().hasDisplayName()) {
                        rawClaimName = ChatColor.stripColor(info.getItemMeta().getDisplayName());
                    }
                }
                if (rawClaimName != null) {
                    String claimName = chunkManager.resolveCanonicalClaimName(player.getUniqueId(), rawClaimName);
                    int countBefore = chunkManager.getPlayerChunkCount(player.getUniqueId());
                    java.util.List<Double> trackedCosts = chunkManager.getGroupTrackedPaidCosts(player.getUniqueId(), claimName);
                    int count = chunkManager.unclaimByName(player.getUniqueId(), claimName);
                    if (count > 0) {
                        chunkManager.saveData();
                        if (messages.isMessageEnabled("unclaim-success")) {
                            player.sendMessage(messages.getFor(player.getUniqueId(), "chunk-unclaim-name-success",
                                    "name", claimName, "count", String.valueOf(count)));
                        }
                        if (economyManager != null) {
                            double refund = economyManager.getUnclaimRefundForTracked(trackedCosts, countBefore);
                            if (refund > 0.0) {
                                economyManager.getProvider().deposit(player, refund);
                                String formatted = economyManager.getProvider().format(refund);
                                player.sendMessage(messages.getFor(player.getUniqueId(), "unclaim-refund-notice",
                                        "amount", formatted, "count", String.valueOf(count)));
                            }
                        }
                        java.util.List<String> cmds = plugin.getConfig().getStringList("event-commands.unclaim-success");
                        for (String cmd : cmds) {
                            String stripped = cmd.startsWith("/") ? cmd.substring(1) : cmd;
                            org.bukkit.Bukkit.dispatchCommand(org.bukkit.Bukkit.getConsoleSender(),
                                    stripped.replace("%player%", player.getName()).replace("%claim%", claimName));
                        }
                    } else {
                        player.sendMessage(messages.getFor(player.getUniqueId(), "chunk-unclaim-fail"));
                    }
                    gui.openDelete(player);
                }
            }
        }

        if (isTransfConf) {
            String confirm = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-confirm"));
            String cancel = ChatColor.stripColor(messages.getFor(player.getUniqueId(), "gui-item-cancel"));
            if (name.equals(cancel)) {
                gui.openTransfer(player, sh.claimName);
                return;
            }

            if (name.equals(confirm)) {
                if (top == null || sh.claimName == null) return;
                // Extract target player from the skull item in slot 13
                ItemStack info = top.getItem(13);
                if (info != null && info.hasItemMeta()) {
                    SkullMeta sm = (SkullMeta) info.getItemMeta();
                    org.bukkit.OfflinePlayer offlineTarget = sm.getOwningPlayer();
                    if (offlineTarget != null) {
                        java.util.UUID targetUUID = offlineTarget.getUniqueId();
                        Player targetOnline = Bukkit.getPlayer(targetUUID);
                        String targetName = targetOnline != null ? targetOnline.getName() : offlineTarget.getName();
                        if (targetName == null) targetName = targetUUID.toString();

                        String canonicalClaim = chunkManager.resolveCanonicalClaimName(player.getUniqueId(), sh.claimName);
                        int groupChunks = chunkManager.getChunksByName(player.getUniqueId(), canonicalClaim).size();
                        int defaultMax = plugin.getConfig().getInt("max-claims-per-player", 10);
                        int maxClaims = chunkManager.getPlayerLimit(targetUUID, defaultMax);
                        if (maxClaims > 0 && chunkManager.getPlayerChunkCount(targetUUID) + groupChunks > maxClaims) {
                            player.sendMessage(ChatColor.RED + targetName + " cannot accept this claim because they would exceed their chunk limit (" + maxClaims + ").");
                            gui.openClaims(player);
                            return;
                        }

                        ChunkManager.TransferResult transfer = chunkManager.transferClaimWithResult(player.getUniqueId(), targetUUID, canonicalClaim);
                        if (transfer.chunksTransferred() > 0) {
                            chunkManager.saveData();
                            String finalName = transfer.finalClaimName();
                            player.sendMessage(messages.getFor(player.getUniqueId(), "transfer-success",
                                    "name", finalName, "player", targetName));
                            if (targetOnline != null) {
                                targetOnline.sendMessage(ChatColor.GREEN + "You have received ownership of claim group '" + finalName + "' (" + transfer.chunksTransferred() + " chunks) from " + player.getName() + "!");
                            }
                        } else {
                            player.sendMessage(ChatColor.RED + "Claim transfer was cancelled.");
                        }
                    }
                }
                gui.openClaims(player);
            }
        }
    }
}

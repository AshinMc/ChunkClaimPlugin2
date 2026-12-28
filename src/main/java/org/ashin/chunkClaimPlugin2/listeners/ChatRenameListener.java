package org.ashin.chunkClaimPlugin2.listeners;

import org.ashin.chunkClaimPlugin2.economy.EconomyManager;
import org.ashin.chunkClaimPlugin2.input.TextInputService;
import org.ashin.chunkClaimPlugin2.managers.ChunkManager;
import org.ashin.chunkClaimPlugin2.managers.MessageManager;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Handles chat-based text input prompts (claim rename, marketplace price, custom input)
 * using thread-safe ConcurrentHashMap state instead of Bukkit EntityMetadata.
 * All Bukkit/PlaceholderAPI/MessageManager work is dispatched onto the main server thread.
 */
public class ChatRenameListener implements Listener {
    private final JavaPlugin plugin;
    private final ChunkManager chunkManager;
    private final MessageManager messages;
    private final EconomyManager economyManager;
    private final TextInputService textInputService;

    public ChatRenameListener(JavaPlugin plugin, ChunkManager chunkManager, MessageManager messages, EconomyManager economyManager) {
        this(plugin, chunkManager, messages, economyManager, new TextInputService());
    }

    public ChatRenameListener(JavaPlugin plugin, ChunkManager chunkManager, MessageManager messages,
                              EconomyManager economyManager, TextInputService textInputService) {
        this.plugin = plugin;
        this.chunkManager = chunkManager;
        this.messages = messages;
        this.economyManager = economyManager;
        this.textInputService = textInputService;
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        textInputService.clear(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        TextInputService.PendingPrompt prompt = textInputService.consumePendingPrompt(player.getUniqueId());
        if (prompt == null) {
            return;
        }

        event.setCancelled(true);
        String rawInput = event.getMessage().trim();

        // Dispatch all message formatting, PlaceholderAPI calls, validation, and claim writes to the main thread
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) return;
            switch (prompt.type()) {
                case RENAME_CLAIM -> handleRename(player, prompt.context(), rawInput);
                case SELL_CLAIM -> handleSell(player, prompt.context(), rawInput);
                case CUSTOM -> {
                    if (prompt.callback() != null) {
                        prompt.callback().accept(rawInput);
                    }
                }
            }
        });
    }

    private void handleRename(Player player, String oldName, String newName) {
        if (newName.equalsIgnoreCase("cancel")) {
            player.sendMessage(messages.getFor(player.getUniqueId(), "rename-cancel"));
            return;
        }

        if (!ChunkManager.isValidClaimName(newName)) {
            player.sendMessage(ChatColor.RED + "Invalid claim name. Use 1-" + ChunkManager.MAX_CLAIM_NAME_LENGTH + " characters (letters, numbers, '_', or '-').");
            return;
        }

        String canonicalOld = chunkManager.resolveCanonicalClaimName(player.getUniqueId(), oldName);
        if (chunkManager.renameClaim(player.getUniqueId(), canonicalOld, newName)) {
            chunkManager.saveData();
            player.sendMessage(messages.getFor(player.getUniqueId(), "rename-success", "name", newName));
        } else {
            player.sendMessage(messages.getFor(player.getUniqueId(), "chunk-name-exists", "name", newName));
        }
    }

    private void handleSell(Player player, String claimName, String input) {
        String canonicalName = chunkManager.resolveCanonicalClaimName(player.getUniqueId(), claimName);
        if (input.equalsIgnoreCase("cancel") || input.equalsIgnoreCase("off") || input.equals("0")) {
            chunkManager.setClaimPrice(player.getUniqueId(), canonicalName, null);
            chunkManager.saveData();
            player.sendMessage(messages.getFor(player.getUniqueId(), "claim-sale-cancelled", "name", canonicalName));
            return;
        }

        try {
            double price = Double.parseDouble(input);
            if (!Double.isFinite(price)) {
                player.sendMessage(ChatColor.RED + "Price must be a finite number greater than zero.");
                return;
            }
            if (price <= 0.0) {
                chunkManager.setClaimPrice(player.getUniqueId(), canonicalName, null);
                chunkManager.saveData();
                player.sendMessage(messages.getFor(player.getUniqueId(), "claim-sale-cancelled", "name", canonicalName));
                return;
            }

            chunkManager.setClaimPrice(player.getUniqueId(), canonicalName, price);
            chunkManager.saveData();
            String formatted = economyManager.getProvider().format(price);
            player.sendMessage(messages.getFor(player.getUniqueId(), "claim-listed-for-sale",
                    "name", canonicalName, "price", formatted));
        } catch (NumberFormatException e) {
            player.sendMessage(ChatColor.RED + "Invalid number format for price.");
        }
    }
}

package org.ashin.chunkClaimPlugin2.input;

import org.ashin.chunkClaimPlugin2.economy.EconomyManager;
import org.ashin.chunkClaimPlugin2.managers.ChunkManager;
import org.ashin.chunkClaimPlugin2.managers.MessageManager;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Chunk;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.UUID;

/**
 * Shared handler that runs pre-flight claim checks and opens the native Paper Dialog UI
 * (or falls back to the thread-safe chat prompt) to name and claim the player's current chunk.
 * Used by both the /chunksettings GUI button and the /chunksettings claim CLI subcommand.
 */
public class ClaimPromptHandler {
    private final JavaPlugin plugin;
    private final ChunkManager chunkManager;
    private final MessageManager messages;
    private final EconomyManager economyManager;
    private final TextInputService textInputService;

    public ClaimPromptHandler(JavaPlugin plugin, ChunkManager chunkManager, MessageManager messages,
                              EconomyManager economyManager, TextInputService textInputService) {
        this.plugin = plugin;
        this.chunkManager = chunkManager;
        this.messages = messages;
        this.economyManager = economyManager;
        this.textInputService = textInputService;
    }

    public void startClaimHerePrompt(Player player) {
        if (!player.hasPermission("ccp.claim")) {
            player.sendMessage(ChatColor.RED + "You do not have permission to claim chunks.");
            return;
        }
        Chunk chunk = player.getLocation().getChunk();
        UUID existingOwner = chunkManager.getChunkOwner(chunk);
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
                submittedName -> finalizeClaim(player, chunk, submittedName)
        );
        if (!openedDialog) {
            player.sendMessage(messages.getFor(player.getUniqueId(), "claim-name-prompt",
                    "name", defaultName, "cost", costLabel));
        }
    }

    private void finalizeClaim(Player player, Chunk chunk, String rawName) {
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
}

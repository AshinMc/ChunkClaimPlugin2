package org.ashin.chunkClaimPlugin2.listeners;

import org.ashin.chunkClaimPlugin2.economy.EconomyManager;
import org.ashin.chunkClaimPlugin2.managers.ChunkManager;
import org.ashin.chunkClaimPlugin2.managers.MessageManager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

public class PlayerJoinLocaleListener implements Listener {
    private final MessageManager messages;
    private final EconomyManager economyManager;
    private final ChunkManager chunkManager;

    public PlayerJoinLocaleListener(MessageManager messages, EconomyManager economyManager) {
        this(messages, economyManager, null);
    }

    public PlayerJoinLocaleListener(MessageManager messages, EconomyManager economyManager, ChunkManager chunkManager) {
        this.messages = messages;
        this.economyManager = economyManager;
        this.chunkManager = chunkManager;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        var uuid = player.getUniqueId();
        if (chunkManager != null) {
            chunkManager.cachePlayerName(uuid, player.getName());
        }
        // If player has no stored locale, initialize with server default
        if (!messages.hasPlayerLocale(uuid)) {
            messages.setPlayerLocale(uuid, messages.getServerDefaultLocale());
        }

        // Deliver any pending claim sale earnings from when the player was offline
        if (economyManager != null && economyManager.isEconomyEnabled()) {
            economyManager.deliverPendingPayments(player);
        }
    }
}

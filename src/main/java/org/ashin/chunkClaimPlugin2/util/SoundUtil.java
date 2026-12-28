package org.ashin.chunkClaimPlugin2.util;

import org.bukkit.entity.Player;

/**
 * Cross-version sound playback utility using string Minecraft sound keys.
 * Avoids hard bytecode references to org.bukkit.Sound (which changed from enum to interface in 1.21.3+).
 */
public final class SoundUtil {

    public static final String UI_BUTTON_CLICK = "minecraft:ui.button.click";
    public static final String ENTITY_ENDERMAN_TELEPORT = "minecraft:entity.enderman.teleport";
    public static final String ENTITY_PLAYER_LEVELUP = "minecraft:entity.player.levelup";

    private SoundUtil() {}

    public static void play(Player player, String soundKey, float volume, float pitch) {
        if (player == null || soundKey == null || soundKey.isBlank()) return;
        try {
            player.playSound(player.getLocation(), soundKey, volume, pitch);
        } catch (Throwable ignored) {
        }
    }
}

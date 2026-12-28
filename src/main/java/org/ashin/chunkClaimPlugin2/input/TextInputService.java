package org.ashin.chunkClaimPlugin2.input;

import org.ashin.chunkClaimPlugin2.config.ConfigMigrator;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Thread-safe pending text input manager for chat prompts and Paper 1.21.6+ native dialogs.
 * Replaces unsafe Bukkit EntityMetadata mutations inside AsyncPlayerChatEvent.
 */
public class TextInputService {

    public static final long PROMPT_TIMEOUT_MS = 60_000L;

    public enum PromptType {
        RENAME_CLAIM,
        SELL_CLAIM,
        CUSTOM
    }

    public record PendingPrompt(PromptType type, String context, long createdAtMs, Consumer<String> callback) {
        public boolean isExpired(long nowMs) {
            return (nowMs - createdAtMs) > PROMPT_TIMEOUT_MS;
        }
    }

    private final Map<UUID, PendingPrompt> pendingPrompts = new ConcurrentHashMap<>();

    public boolean shouldUseDialogs(JavaPlugin plugin) {
        if (plugin == null) return false;
        String mode = ConfigMigrator.getNonBlankString(plugin.getConfig(), "ui.input-mode", "AUTO").toUpperCase();
        return mode.equals("AUTO") && PaperDialogInputService.isSupported();
    }

    /**
     * Prompts the player for text input using Paper 1.21.6+ native Dialog UI when available
     * and enabled, otherwise falling back seamlessly to a thread-safe chat prompt.
     *
     * @return true if a native dialog was opened, false if chat fallback was armed.
     */
    public boolean promptText(JavaPlugin plugin, Player player,
                              String title, String body, String inputLabel, String initialValue, int maxLength,
                              String confirmLabel, String cancelLabel,
                              Consumer<String> onSubmit) {
        if (shouldUseDialogs(plugin) && PaperDialogInputService.openTextDialog(
                plugin, player, title, body, inputLabel, initialValue, maxLength, confirmLabel, cancelLabel, onSubmit)) {
            pendingPrompts.remove(player.getUniqueId());
            return true;
        }
        startCustomPrompt(player.getUniqueId(), title, onSubmit);
        return false;
    }

    public void startRenamePrompt(UUID playerId, String claimName) {
        if (playerId == null || claimName == null) return;
        pendingPrompts.put(playerId, new PendingPrompt(PromptType.RENAME_CLAIM, claimName, System.currentTimeMillis(), null));
    }

    public void startSellPrompt(UUID playerId, String claimName) {
        if (playerId == null || claimName == null) return;
        pendingPrompts.put(playerId, new PendingPrompt(PromptType.SELL_CLAIM, claimName, System.currentTimeMillis(), null));
    }

    public void startCustomPrompt(UUID playerId, String context, Consumer<String> callback) {
        if (playerId == null || callback == null) return;
        pendingPrompts.put(playerId, new PendingPrompt(PromptType.CUSTOM, context, System.currentTimeMillis(), callback));
    }

    /**
     * Atomically removes and returns the active prompt for playerId if present and not expired.
     * Returns null if there is no prompt or if it has expired.
     */
    public PendingPrompt consumePendingPrompt(UUID playerId) {
        if (playerId == null) return null;
        PendingPrompt prompt = pendingPrompts.remove(playerId);
        if (prompt == null || prompt.isExpired(System.currentTimeMillis())) {
            return null;
        }
        return prompt;
    }

    public void clear(UUID playerId) {
        if (playerId != null) {
            pendingPrompts.remove(playerId);
        }
    }

    public void clearAll() {
        pendingPrompts.clear();
    }
}

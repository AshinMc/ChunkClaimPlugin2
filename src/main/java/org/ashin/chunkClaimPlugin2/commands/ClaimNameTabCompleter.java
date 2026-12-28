package org.ashin.chunkClaimPlugin2.commands;

import org.ashin.chunkClaimPlugin2.managers.ChunkManager;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Shared tab-completer suggesting a player's own claim group names.
 */
public class ClaimNameTabCompleter implements TabCompleter {
    private final ChunkManager chunkManager;

    public ClaimNameTabCompleter(ChunkManager chunkManager) {
        this.chunkManager = chunkManager;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!(sender instanceof Player player) || args.length != 1) {
            return Collections.emptyList();
        }
        String prefix = args[0].toLowerCase();
        List<String> matches = new ArrayList<>();
        for (String name : chunkManager.getPlayerClaimNames(player.getUniqueId())) {
            if (name.toLowerCase().startsWith(prefix)) {
                matches.add(name);
            }
        }
        return matches;
    }
}

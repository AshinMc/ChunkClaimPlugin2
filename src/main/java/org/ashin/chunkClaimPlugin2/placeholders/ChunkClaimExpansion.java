package org.ashin.chunkClaimPlugin2.placeholders;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.ashin.chunkClaimPlugin2.economy.EconomyManager;
import org.ashin.chunkClaimPlugin2.managers.ChunkManager;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

public class ChunkClaimExpansion extends PlaceholderExpansion {
    private final JavaPlugin plugin;
    private final ChunkManager chunkManager;
    private final EconomyManager economyManager;

    public ChunkClaimExpansion(JavaPlugin plugin, ChunkManager chunkManager) {
        this(plugin, chunkManager, null);
    }

    public ChunkClaimExpansion(JavaPlugin plugin, ChunkManager chunkManager, EconomyManager economyManager) {
        this.plugin = plugin;
        this.chunkManager = chunkManager;
        this.economyManager = economyManager;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "ccp";
    }

    @Override
    public @NotNull String getAuthor() {
        return "Ashin";
    }

    @Override
    public @NotNull String getVersion() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public @Nullable String onRequest(OfflinePlayer offlinePlayer, @NotNull String params) {
        String lower = params.toLowerCase();

        // Server-wide total claims
        if (lower.equals("total_claims")) {
            return String.valueOf(chunkManager.getTotalClaimedChunkCount());
        }

        // Underscore-safe world total claims: %ccp_<world>_totalchunks% or %ccp_total_chunks_<world>%
        if (lower.endsWith("_totalchunks") && params.length() > "_totalchunks".length()) {
            String worldName = params.substring(0, params.length() - "_totalchunks".length());
            return String.valueOf(chunkManager.getWorldClaimCount(worldName));
        }
        if (lower.startsWith("total_chunks_") && params.length() > "total_chunks_".length()) {
            String worldName = params.substring("total_chunks_".length());
            return String.valueOf(chunkManager.getWorldClaimCount(worldName));
        }

        if (offlinePlayer == null) return null;

        UUID uuid = offlinePlayer.getUniqueId();

        // Per-player total chunks (with %ccp_chunks% alias)
        if (lower.equals("claimed_chunks") || lower.equals("chunks")) {
            return String.valueOf(chunkManager.getPlayerChunkCount(uuid));
        }

        // Max claim limit
        if (lower.equals("max_chunks")) {
            int defaultMax = plugin.getConfig().getInt("max-claims-per-player", 10);
            int limit = chunkManager.getPlayerLimit(uuid, defaultMax);
            return limit == 0 ? "Unlimited" : String.valueOf(limit);
        }

        // Remaining claim slots
        if (lower.equals("remaining_claims")) {
            int defaultMax = plugin.getConfig().getInt("max-claims-per-player", 10);
            int limit = chunkManager.getPlayerLimit(uuid, defaultMax);
            if (limit == 0) return "Unlimited";
            int owned = chunkManager.getPlayerChunkCount(uuid);
            return String.valueOf(Math.max(0, limit - owned));
        }

        // Economy placeholders for next claim
        if (lower.equals("next_cost")) {
            double cost = computeNextCost(uuid);
            return formatNumeric(cost);
        }
        if (lower.equals("next_cost_formatted")) {
            double cost = computeNextCost(uuid);
            if (cost <= 0.0 || economyManager == null) return "Free";
            return economyManager.getProvider().format(cost);
        }

        // Per-player per-world chunk counts (underscore-safe)
        if (lower.startsWith("chunks_") && params.length() > "chunks_".length()) {
            String worldName = params.substring("chunks_".length());
            return String.valueOf(chunkManager.getPlayerWorldChunkCount(uuid, worldName));
        }
        if (lower.endsWith("_chunks") && params.length() > "_chunks".length()) {
            String worldName = params.substring(0, params.length() - "_chunks".length());
            return String.valueOf(chunkManager.getPlayerWorldChunkCount(uuid, worldName));
        }

        // Online player location / chunk context placeholders
        if (offlinePlayer.isOnline()) {
            Player player = offlinePlayer.getPlayer();
            if (player != null) {
                if (lower.equals("can_afford")) {
                    return String.valueOf(checkCanAfford(player, computeNextCost(uuid)));
                }

                org.bukkit.Location loc = player.getLocation();
                if (loc.getWorld() == null) return null;
                int cx = loc.getBlockX() >> 4;
                int cz = loc.getBlockZ() >> 4;
                String chunkKey = chunkManager.getChunkKey(loc.getWorld().getName(), cx, cz);
                UUID owner = chunkManager.getChunkOwner(chunkKey);

                if (lower.equals("is_claimed")) {
                    return owner != null ? "true" : "false";
                }

                if (lower.equals("can_claim_here")) {
                    if (owner != null) return "false";
                    if (chunkManager.isWorldDisabled(loc.getWorld())) return "false";
                    int defaultMax = plugin.getConfig().getInt("max-claims-per-player", 10);
                    int limit = chunkManager.getPlayerLimit(uuid, defaultMax);
                    int owned = chunkManager.getPlayerChunkCount(uuid);
                    if (limit > 0 && owned >= limit) return "false";
                    if (!checkCanAfford(player, computeNextCost(uuid))) return "false";
                    if (Bukkit.isPrimaryThread()) {
                        try {
                            if (!chunkManager.worldGuardHandler.canClaimChunk(loc.getWorld().getChunkAt(cx, cz), player)) {
                                return "false";
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    return "true";
                }

                if (lower.equals("chunk_owner") || lower.equals("chunkowner")) {
                    if (owner == null) return "Unclaimed";
                    Player onlineOwner = Bukkit.getPlayer(owner);
                    String name = onlineOwner != null ? onlineOwner.getName() : chunkManager.getCachedOwnerName(owner);
                    if (name == null && Bukkit.isPrimaryThread()) {
                        name = Bukkit.getOfflinePlayer(owner).getName();
                        if (name != null) chunkManager.cachePlayerName(owner, name);
                    }
                    return name != null ? name : "Unknown";
                }

                if (lower.equals("chunk_owner_uuid") || lower.equals("chunkowner_uuid")) {
                    return owner != null ? owner.toString() : "None";
                }

                if (lower.equals("claim_name") || lower.equals("chunkname")) {
                    if (owner == null) return "None";
                    String name = chunkManager.getChunkClaimName(chunkKey);
                    return name != null ? name : "world";
                }

                if (lower.equals("is_for_sale")) {
                    if (owner == null) return "false";
                    String name = chunkManager.getChunkClaimName(chunkKey);
                    return String.valueOf(name != null && chunkManager.isClaimForSale(owner, name));
                }

                if (lower.equals("claim_price")) {
                    if (owner == null) return "0";
                    String name = chunkManager.getChunkClaimName(chunkKey);
                    if (name != null && chunkManager.isClaimForSale(owner, name)) {
                        Double price = chunkManager.getClaimPrice(owner, name);
                        return price != null ? formatNumeric(price) : "0";
                    }
                    return "0";
                }
            }
        }

        return null;
    }

    private double computeNextCost(UUID uuid) {
        if (economyManager == null || !economyManager.isEconomyEnabled()) {
            return 0.0;
        }
        int owned = chunkManager.getPlayerChunkCount(uuid);
        int paidOwned = chunkManager.getPlayerPaidChunkCount(uuid);
        return economyManager.getClaimCost(owned, paidOwned);
    }

    private boolean checkCanAfford(Player player, double cost) {
        if (cost <= 0.0 || economyManager == null || !economyManager.isEconomyEnabled()) {
            return true;
        }
        try {
            return economyManager.getProvider().has(player, cost);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private String formatNumeric(double value) {
        if (!Double.isFinite(value) || value <= 0.0) return "0";
        if (value == Math.rint(value)) {
            return String.valueOf((long) value);
        }
        return String.format(java.util.Locale.ROOT, "%.2f", value);
    }
}

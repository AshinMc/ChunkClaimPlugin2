package org.ashin.chunkClaimPlugin2.managers;

import org.ashin.chunkClaimPlugin2.data.ChunkData;
import org.ashin.chunkClaimPlugin2.handlers.NoopWorldGuardBridge;
import org.ashin.chunkClaimPlugin2.handlers.WG7WorldGuardBridge;
import org.ashin.chunkClaimPlugin2.handlers.WorldGuardBridge;
import org.bukkit.Chunk;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manages chunk claims with named claim groups.
 * Each claim has: chunkKey -> { owner UUID, claim name }.
 * A "claim group" is all chunks sharing the same (owner, name).
 */
public class ChunkManager {
    private final JavaPlugin plugin;
    // chunkKey -> owner UUID
    private final Map<String, UUID> chunkOwners = new ConcurrentHashMap<>();
    // chunkKey -> claim name
    private final Map<String, String> chunkNames = new ConcurrentHashMap<>();
    // Trust: "ownerUUID:claimNameLowerCase" -> Set of trusted player UUIDs
    private final Map<String, Set<UUID>> trustedPlayers = new ConcurrentHashMap<>();
    // Claim flags: "ownerUUID:claimNameLowerCase" -> { flagName -> enabled }
    private final Map<String, Map<String, Boolean>> claimFlags = new ConcurrentHashMap<>();
    // Player individual limits: UUID -> limit
    private final Map<UUID, Integer> playerLimits = new ConcurrentHashMap<>();
    // Claim marketplace prices: "ownerUUID:claimNameLowerCase" -> price
    private final Map<String, Double> claimPrices = new ConcurrentHashMap<>();
    // Recorded original server purchase cost per chunk key ("world:x:z" -> cost; 0.0 for free/traded chunks)
    private final Map<String, Double> chunkPaidCosts = new ConcurrentHashMap<>();
    private final File dataFile;
    private FileConfiguration dataConfig;
    public final WorldGuardBridge worldGuardHandler;
    private final ExecutorService saveExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "CCP-Async-Persistence");
        t.setDaemon(true);
        return t;
    });

    // Cached config settings for zero-overhead hot-path lookups
    private final Map<String, Boolean> defaultFlagCache = new ConcurrentHashMap<>();
    private final Set<String> disabledWorldsCache = ConcurrentHashMap.newKeySet();
    private volatile boolean wildernessEnabledCache = false;
    private final Set<String> wildernessWorldsCache = ConcurrentHashMap.newKeySet();
    private final Map<String, Boolean> wildernessActionsCache = new ConcurrentHashMap<>();

    // O(1) maintained indexes for fast placeholder and limit checks
    private final Map<UUID, AtomicInteger> playerChunkCounts = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> worldChunkCounts = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, AtomicInteger>> playerWorldChunkCounts = new ConcurrentHashMap<>();
    private final Map<UUID, String> knownOwnerNames = new ConcurrentHashMap<>();

    public ChunkManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.dataFile = new File(plugin.getDataFolder(), "chunkclaims.yml");
        this.dataConfig = YamlConfiguration.loadConfiguration(dataFile);
        boolean hasWG = plugin.getServer().getPluginManager().isPluginEnabled("WorldGuard");
        WorldGuardBridge wgBridge = new NoopWorldGuardBridge();
        if (hasWG) {
            try {
                wgBridge = new WG7WorldGuardBridge();
            } catch (Throwable t) {
                plugin.getLogger().warning("WorldGuard detected but bridge failed to initialize (" + t.getMessage() + "). Disabling WorldGuard checks.");
            }
        }
        this.worldGuardHandler = wgBridge;
        reloadConfigCache();
        loadData();
    }

    /**
     * Refreshes cached claim flag defaults and disabled worlds from config.yml.
     */
    public void reloadConfigCache() {
        defaultFlagCache.clear();
        disabledWorldsCache.clear();
        if (plugin == null || plugin.getConfig() == null) {
            defaultFlagCache.putAll(DEFAULT_FLAGS);
            return;
        }
        FileConfiguration cfg = plugin.getConfig();
        for (String flag : ALL_FLAGS) {
            boolean val;
            if (FLAG_PVP.equals(flag)) {
                if (cfg.contains("claim-flags.block-pvp")) {
                    val = readFlagBoolean(cfg, "claim-flags.block-pvp", DEFAULT_FLAGS.getOrDefault(flag, true));
                } else if (cfg.contains("claim-flags.pvp")) {
                    val = readFlagBoolean(cfg, "claim-flags.pvp", DEFAULT_FLAGS.getOrDefault(flag, true));
                } else {
                    val = DEFAULT_FLAGS.getOrDefault(flag, true);
                }
            } else if (cfg.contains("claim-flags." + flag)) {
                val = readFlagBoolean(cfg, "claim-flags." + flag, DEFAULT_FLAGS.getOrDefault(flag, false));
            } else {
                val = DEFAULT_FLAGS.getOrDefault(flag, false);
            }
            defaultFlagCache.put(flag, val);
        }
        for (String worldName : cfg.getStringList("disabled-worlds")) {
            if (worldName != null && !worldName.isBlank()) {
                disabledWorldsCache.add(worldName.trim().toLowerCase());
            }
        }

        wildernessWorldsCache.clear();
        wildernessActionsCache.clear();
        wildernessEnabledCache = cfg.getBoolean("wilderness-protection.enabled", false);
        for (String worldName : cfg.getStringList("wilderness-protection.worlds")) {
            if (worldName != null && !worldName.isBlank()) {
                wildernessWorldsCache.add(worldName.trim().toLowerCase());
            }
        }
        wildernessActionsCache.put("block-break", cfg.getBoolean("wilderness-protection.block-break", true));
        wildernessActionsCache.put("block-place", cfg.getBoolean("wilderness-protection.block-place", true));
        wildernessActionsCache.put("block-interact", cfg.getBoolean("wilderness-protection.block-interact", false));
        wildernessActionsCache.put("block-buckets", cfg.getBoolean("wilderness-protection.block-buckets", true));
        wildernessActionsCache.put("block-explosions", cfg.getBoolean("wilderness-protection.block-explosions", true));
        wildernessActionsCache.put("block-outward-spread", cfg.getBoolean("wilderness-protection.block-outward-spread", true));
    }

    /**
     * Returns true if wilderness protection ("Plot Mode") is active for the specified world and action.
     */
    public boolean isWildernessProtected(org.bukkit.World world, String action) {
        if (!wildernessEnabledCache || world == null) return false;
        if (!wildernessWorldsCache.isEmpty() && !wildernessWorldsCache.contains(world.getName().toLowerCase())) {
            return false;
        }
        return wildernessActionsCache.getOrDefault(action, true);
    }

    private boolean readFlagBoolean(FileConfiguration cfg, String path, boolean fallback) {
        Object raw = cfg.get(path);
        if (raw instanceof Boolean b) return b;
        if (raw instanceof String s) {
            String trimmed = s.trim().toLowerCase();
            if (trimmed.equals("true") || trimmed.startsWith("true#")) return true;
            if (trimmed.equals("false") || trimmed.startsWith("false#")) return false;
        }
        return fallback;
    }

    public static final int MAX_CLAIM_NAME_LENGTH = 24;
    private static final java.util.regex.Pattern CLAIM_NAME_PATTERN = java.util.regex.Pattern.compile("^[a-zA-Z0-9_-]+$");

    /**
     * Validates that a claim name is 1-24 characters matching [a-zA-Z0-9_-].
     */
    public static boolean isValidClaimName(String name) {
        return name != null && !name.isEmpty() && name.length() <= MAX_CLAIM_NAME_LENGTH
                && CLAIM_NAME_PATTERN.matcher(name).matches();
    }

    /**
     * Generates a unique default claim name (e.g. Claim_1) not already used by the player.
     */
    public String generateDefaultClaimName(UUID playerId) {
        int next = getPlayerClaimNames(playerId).size() + 1;
        while (hasClaimName(playerId, "Claim_" + next)) {
            next++;
        }
        return "Claim_" + next;
    }

    // ── Basic chunk operations ──

    public boolean isWorldDisabled(org.bukkit.World world) {
        if (world == null) return false;
        return disabledWorldsCache.contains(world.getName().toLowerCase());
    }

    public boolean canClaimChunk(Chunk chunk, Player player) {
        if (isWorldDisabled(chunk.getWorld())) return false;
        String chunkKey = getChunkKey(chunk);
        if (chunkOwners.containsKey(chunkKey)) return false;
        return worldGuardHandler.canClaimChunk(chunk, player);
    }

    public UUID getChunkOwner(Chunk chunk) {
        return chunkOwners.get(getChunkKey(chunk));
    }

    public UUID getChunkOwner(String chunkKey) {
        return chunkOwners.get(chunkKey);
    }

    public String getChunkClaimName(Chunk chunk) {
        return chunkNames.get(getChunkKey(chunk));
    }

    public String getChunkClaimName(String chunkKey) {
        return chunkNames.get(chunkKey);
    }

    /**
     * Check if a chunk is claimed.
     */
    public boolean isChunkClaimed(Chunk chunk) {
        return chunkOwners.containsKey(getChunkKey(chunk));
    }

    // ── Claim with name ──

    /**
     * Claim a chunk with a given name. Returns true on success.
     */
    public boolean claimChunk(Player player, Chunk chunk, String name) {
        if (!canClaimChunk(chunk, player)) return false;
        org.ashin.chunkClaimPlugin2.api.events.ChunkClaimEvent event = new org.ashin.chunkClaimPlugin2.api.events.ChunkClaimEvent(player, chunk, name);
        plugin.getServer().getPluginManager().callEvent(event);
        if (event.isCancelled()) return false;
        name = event.getClaimName();
        String key = getChunkKey(chunk);
        chunkOwners.put(key, player.getUniqueId());
        chunkNames.put(key, name);
        cachePlayerName(player.getUniqueId(), player.getName());
        incrementCounts(player.getUniqueId(), chunk.getWorld().getName());
        return true;
    }

    /** Legacy: claim with default name */
    public boolean claimChunk(Player player, Chunk chunk) {
        return claimChunk(player, chunk, "world");
    }

    // ── Unclaim operations ──

    public boolean unclaimChunk(Player player, Chunk chunk) {
        String key = getChunkKey(chunk);
        UUID owner = chunkOwners.get(key);
        if (owner == null || !owner.equals(player.getUniqueId())) return false;
        String claimName = chunkNames.getOrDefault(key, "world");
        org.ashin.chunkClaimPlugin2.api.events.ChunkUnclaimEvent event = new org.ashin.chunkClaimPlugin2.api.events.ChunkUnclaimEvent(owner, claimName, chunk);
        plugin.getServer().getPluginManager().callEvent(event);
        if (event.isCancelled()) return false;
        chunkOwners.remove(key);
        chunkNames.remove(key);
        chunkPaidCosts.remove(key);
        decrementCounts(owner, chunk.getWorld().getName());
        cleanupGroupIfEmpty(owner, claimName);
        return true;
    }

    public boolean unclaimChunk(UUID playerId, String world, int x, int z) {
        String key = getChunkKey(world, x, z);
        UUID owner = chunkOwners.get(key);
        if (owner == null || !owner.equals(playerId)) return false;
        String claimName = chunkNames.getOrDefault(key, "world");
        org.ashin.chunkClaimPlugin2.api.events.ChunkUnclaimEvent event = new org.ashin.chunkClaimPlugin2.api.events.ChunkUnclaimEvent(owner, claimName, null);
        plugin.getServer().getPluginManager().callEvent(event);
        if (event.isCancelled()) return false;
        chunkOwners.remove(key);
        chunkNames.remove(key);
        chunkPaidCosts.remove(key);
        decrementCounts(owner, world);
        cleanupGroupIfEmpty(owner, claimName);
        return true;
    }

    private void cleanupGroupIfEmpty(UUID owner, String claimName) {
        if (!hasClaimName(owner, claimName)) {
            String tk = trustKey(owner, claimName);
            trustedPlayers.remove(tk);
            claimFlags.remove(tk);
            claimPrices.remove(tk);
        }
    }

    /**
     * Rename an entire named claim group.
     * @return true if successful, false if name already exists or not found
     */
    public boolean renameClaim(UUID playerId, String oldName, String newName) {
        if (hasClaimName(playerId, newName)) return false;
        org.ashin.chunkClaimPlugin2.api.events.ChunkRenameEvent event = new org.ashin.chunkClaimPlugin2.api.events.ChunkRenameEvent(playerId, oldName, newName);
        plugin.getServer().getPluginManager().callEvent(event);
        if (event.isCancelled()) return false;
        newName = event.getNewName();

        boolean renamed = false;
        for (Map.Entry<String, UUID> entry : chunkOwners.entrySet()) {
            if (entry.getValue().equals(playerId)) {
                String n = chunkNames.getOrDefault(entry.getKey(), "world");
                if (n.equalsIgnoreCase(oldName)) {
                    chunkNames.put(entry.getKey(), newName);
                    renamed = true;
                }
            }
        }

        if (renamed) {
            String oldKey = trustKey(playerId, oldName);
            String newKey = trustKey(playerId, newName);

            if (trustedPlayers.containsKey(oldKey)) {
                trustedPlayers.put(newKey, trustedPlayers.remove(oldKey));
            }
            if (claimFlags.containsKey(oldKey)) {
                claimFlags.put(newKey, claimFlags.remove(oldKey));
            }
            if (claimPrices.containsKey(oldKey)) {
                claimPrices.put(newKey, claimPrices.remove(oldKey));
            }
        }
        return renamed;
    }

    public record TransferResult(int chunksTransferred, String finalClaimName) {}

    /**
     * Computes a unique claim name for newOwner when transferring a claim group so it never
     * collides with or merges into an existing claim group owned by newOwner.
     */
    public String resolveUniqueTransferName(UUID newOwner, String desiredName) {
        String base = (desiredName != null && !desiredName.isBlank()) ? desiredName : "Claim";
        if (!hasClaimName(newOwner, base)) {
            return base;
        }
        int suffix = 2;
        while (true) {
            String suffixStr = "_" + suffix;
            int maxBaseLen = Math.max(1, MAX_CLAIM_NAME_LENGTH - suffixStr.length());
            String trimmedBase = base.length() > maxBaseLen ? base.substring(0, maxBaseLen) : base;
            String candidate = trimmedBase + suffixStr;
            if (!hasClaimName(newOwner, candidate)) {
                return candidate;
            }
            suffix++;
        }
    }

    /**
     * Transfer a named claim group from one owner to another.
     * @return number of chunks transferred
     */
    public int transferClaim(UUID oldOwner, UUID newOwner, String claimName) {
        return transferClaimWithResult(oldOwner, newOwner, claimName).chunksTransferred();
    }

    /**
     * Transfers a named claim group from one owner to another without merging into
     * any existing claim of the same name owned by newOwner.
     */
    public TransferResult transferClaimWithResult(UUID oldOwner, UUID newOwner, String claimName) {
        if (oldOwner.equals(newOwner)) return new TransferResult(0, claimName);
        String canonicalOld = resolveCanonicalClaimName(oldOwner, claimName);
        org.ashin.chunkClaimPlugin2.api.events.ChunkTransferEvent event = new org.ashin.chunkClaimPlugin2.api.events.ChunkTransferEvent(oldOwner, newOwner, canonicalOld);
        plugin.getServer().getPluginManager().callEvent(event);
        if (event.isCancelled()) return new TransferResult(0, canonicalOld);

        String finalName = resolveUniqueTransferName(newOwner, canonicalOld);
        int transferred = 0;
        for (Map.Entry<String, UUID> entry : chunkOwners.entrySet()) {
            if (entry.getValue().equals(oldOwner)) {
                String n = chunkNames.getOrDefault(entry.getKey(), "world");
                if (n.equalsIgnoreCase(canonicalOld)) {
                    entry.setValue(newOwner);
                    chunkNames.put(entry.getKey(), finalName);
                    // Traded/transferred claims carry zero server refund value to prevent refund arbitrage
                    chunkPaidCosts.put(entry.getKey(), 0.0);
                    String worldName = extractWorldFromKey(entry.getKey());
                    if (worldName != null) {
                        decrementPlayerCountsOnly(oldOwner, worldName);
                        incrementPlayerCountsOnly(newOwner, worldName);
                    }
                    transferred++;
                }
            }
        }

        if (transferred > 0) {
            String oldKey = trustKey(oldOwner, canonicalOld);
            String newKey = trustKey(newOwner, finalName);

            // Clear seller's trusted players upon ownership transfer so friends do not retain access
            trustedPlayers.remove(oldKey);
            if (claimFlags.containsKey(oldKey)) {
                claimFlags.put(newKey, claimFlags.remove(oldKey));
            }
            // Only remove the seller's listing; never touch any existing listing belonging to newOwner
            claimPrices.remove(oldKey);
        }
        return new TransferResult(transferred, finalName);
    }

    /**
     * Unclaim an entire named claim group (all chunks with matching name for this player).
     * @return number of chunks unclaimed
     */
    public int unclaimByName(UUID playerId, String name) {
        org.ashin.chunkClaimPlugin2.api.events.ChunkUnclaimEvent event = new org.ashin.chunkClaimPlugin2.api.events.ChunkUnclaimEvent(playerId, name, null);
        plugin.getServer().getPluginManager().callEvent(event);
        if (event.isCancelled()) return 0;

        List<String> toRemove = new ArrayList<>();
        for (Map.Entry<String, UUID> entry : chunkOwners.entrySet()) {
            if (entry.getValue().equals(playerId)) {
                String n = chunkNames.getOrDefault(entry.getKey(), "world");
                if (n.equalsIgnoreCase(name)) {
                    toRemove.add(entry.getKey());
                }
            }
        }
        for (String key : toRemove) {
            chunkOwners.remove(key);
            chunkNames.remove(key);
            chunkPaidCosts.remove(key);
            String worldName = extractWorldFromKey(key);
            if (worldName != null) {
                decrementCounts(playerId, worldName);
            }
        }
        // Clean up trust, flag, and price data for this claim group
        if (!toRemove.isEmpty()) {
            String tk = trustKey(playerId, name);
            trustedPlayers.remove(tk);
            claimFlags.remove(tk);
            claimPrices.remove(tk);
        }
        return toRemove.size();
    }

    // ── Admin unclaim operations ──

    public static class AdminUnclaimResult {
        public final UUID owner;
        public final String claimName;
        public final boolean success;
        public final int remainingInGroup;

        public AdminUnclaimResult(UUID owner, String claimName, boolean success, int remainingInGroup) {
            this.owner = owner;
            this.claimName = claimName;
            this.success = success;
            this.remainingInGroup = remainingInGroup;
        }
    }

    /**
     * Forcibly unclaim a specific chunk by an admin regardless of ownership.
     */
    public AdminUnclaimResult adminUnclaimChunk(Chunk chunk) {
        String key = getChunkKey(chunk);
        UUID owner = chunkOwners.get(key);
        if (owner == null) return null;
        String claimName = chunkNames.getOrDefault(key, "world");

        org.ashin.chunkClaimPlugin2.api.events.ChunkUnclaimEvent event =
                new org.ashin.chunkClaimPlugin2.api.events.ChunkUnclaimEvent(owner, claimName, chunk);
        plugin.getServer().getPluginManager().callEvent(event);
        if (event.isCancelled()) return new AdminUnclaimResult(owner, claimName, false, -1);

        chunkOwners.remove(key);
        chunkNames.remove(key);
        chunkPaidCosts.remove(key);
        decrementCounts(owner, chunk.getWorld().getName());

        int remaining = 0;
        for (Map.Entry<String, UUID> entry : chunkOwners.entrySet()) {
            if (entry.getValue().equals(owner)) {
                String n = chunkNames.getOrDefault(entry.getKey(), "world");
                if (n.equalsIgnoreCase(claimName)) remaining++;
            }
        }

        if (remaining == 0) {
            String tk = trustKey(owner, claimName);
            trustedPlayers.remove(tk);
            claimFlags.remove(tk);
            claimPrices.remove(tk);
        }
        return new AdminUnclaimResult(owner, claimName, true, remaining);
    }

    /**
     * Forcibly unclaim an entire claim group for a specific player by an admin.
     */
    public int adminUnclaimGroup(UUID targetOwner, String claimName) {
        return unclaimByName(targetOwner, claimName);
    }

    /**
     * Forcibly unclaim ALL chunks owned by a player across all their claim groups.
     */
    public int adminUnclaimAll(UUID targetOwner) {
        List<String> toRemove = new ArrayList<>();
        Set<String> affectedGroups = new HashSet<>();
        for (Map.Entry<String, UUID> entry : chunkOwners.entrySet()) {
            if (entry.getValue().equals(targetOwner)) {
                toRemove.add(entry.getKey());
                affectedGroups.add(chunkNames.getOrDefault(entry.getKey(), "world"));
            }
        }
        for (String key : toRemove) {
            chunkOwners.remove(key);
            chunkNames.remove(key);
            chunkPaidCosts.remove(key);
            String worldName = extractWorldFromKey(key);
            if (worldName != null) {
                decrementCounts(targetOwner, worldName);
            }
        }
        for (String group : affectedGroups) {
            String tk = trustKey(targetOwner, group);
            trustedPlayers.remove(tk);
            claimFlags.remove(tk);
            claimPrices.remove(tk);
        }
        return toRemove.size();
    }

    /**
     * Records the original server purchase cost of a chunk (0.0 for free/transferred claims).
     */
    public void setChunkPaidCost(Chunk chunk, double cost) {
        chunkPaidCosts.put(getChunkKey(chunk), Math.max(0.0, cost));
    }

    /**
     * Returns the recorded paid cost for a chunk, or null if untracked (legacy chunk).
     */
    public Double getTrackedChunkPaidCost(Chunk chunk) {
        return chunkPaidCosts.get(getChunkKey(chunk));
    }

    /**
     * Counts how many chunks owned by a player have a recorded positive server purchase cost.
     * Used to prevent selective unclaiming of free chunks from resetting the free starter tier.
     */
    public int getPlayerPaidChunkCount(UUID playerId) {
        if (playerId == null) return 0;
        int count = 0;
        for (Map.Entry<String, UUID> entry : chunkOwners.entrySet()) {
            if (entry.getValue().equals(playerId)) {
                Double paid = chunkPaidCosts.get(entry.getKey());
                if (paid != null && Double.isFinite(paid) && paid > 0.0) {
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * Returns recorded paid costs (nullable entries for legacy chunks) for all chunks in a claim group.
     */
    public List<Double> getGroupTrackedPaidCosts(UUID playerId, String claimName) {
        List<Double> costs = new ArrayList<>();
        for (Map.Entry<String, UUID> entry : chunkOwners.entrySet()) {
            if (entry.getValue().equals(playerId)) {
                String n = chunkNames.getOrDefault(entry.getKey(), "world");
                if (n.equalsIgnoreCase(claimName)) {
                    costs.add(chunkPaidCosts.get(entry.getKey()));
                }
            }
        }
        return costs;
    }

    // ── Claim marketplace operations ──

    public void setClaimPrice(UUID owner, String claimName, Double price) {
        String key = trustKey(owner, claimName);
        if (price == null || !Double.isFinite(price) || price <= 0.0) {
            claimPrices.remove(key);
        } else {
            claimPrices.put(key, price);
        }
    }

    public Double getClaimPrice(UUID owner, String claimName) {
        return claimPrices.get(trustKey(owner, claimName));
    }

    public boolean isClaimForSale(UUID owner, String claimName) {
        Double p = getClaimPrice(owner, claimName);
        return p != null && p > 0.0;
    }

    public Map<String, Double> getAllClaimsForSale() {
        return new HashMap<>(claimPrices);
    }

    // ── Query operations ──

    /**
     * Get all individual chunks owned by a player (with claim names set).
     */
    public List<ChunkData> getPlayerChunks(UUID playerId) {
        List<ChunkData> result = new ArrayList<>();
        for (Map.Entry<String, UUID> entry : chunkOwners.entrySet()) {
            if (entry.getValue().equals(playerId)) {
                ChunkData cd = parseChunkKey(entry.getKey());
                if (cd != null) {
                    cd.setClaimName(chunkNames.getOrDefault(entry.getKey(), "world"));
                    result.add(cd);
                }
            }
        }
        return result;
    }

    /**
     * Get the distinct claim group names for a player (deduplicated case-insensitively, preserving first casing).
     */
    public List<String> getPlayerClaimNames(UUID playerId) {
        Map<String, String> names = new LinkedHashMap<>();
        for (Map.Entry<String, UUID> entry : chunkOwners.entrySet()) {
            if (entry.getValue().equals(playerId)) {
                String n = chunkNames.getOrDefault(entry.getKey(), "world");
                names.putIfAbsent(n.toLowerCase(), n);
            }
        }
        return new ArrayList<>(names.values());
    }

    /**
     * Returns the canonical stored casing of a player's claim group name if it exists (case-insensitive match),
     * otherwise returns the provided name unchanged.
     */
    public String resolveCanonicalClaimName(UUID playerId, String name) {
        if (playerId == null || name == null) return name;
        for (Map.Entry<String, UUID> entry : chunkOwners.entrySet()) {
            if (entry.getValue().equals(playerId)) {
                String existing = chunkNames.getOrDefault(entry.getKey(), "world");
                if (existing.equalsIgnoreCase(name)) {
                    return existing;
                }
            }
        }
        return name;
    }

    /**
     * Get all chunks in a named claim group for a player.
     */
    public List<ChunkData> getChunksByName(UUID playerId, String name) {
        List<ChunkData> result = new ArrayList<>();
        for (Map.Entry<String, UUID> entry : chunkOwners.entrySet()) {
            if (entry.getValue().equals(playerId)) {
                String n = chunkNames.getOrDefault(entry.getKey(), "world");
                if (n.equalsIgnoreCase(name)) {
                    ChunkData cd = parseChunkKey(entry.getKey());
                    if (cd != null) {
                        cd.setClaimName(n);
                        result.add(cd);
                    }
                }
            }
        }
        return result;
    }

    /**
     * Returns total number of individual chunks a player owns (O(1) cached counter).
     */
    public int getPlayerChunkCount(UUID playerId) {
        if (playerId == null) return 0;
        AtomicInteger counter = playerChunkCounts.get(playerId);
        return counter != null ? Math.max(0, counter.get()) : 0;
    }

    /**
     * Returns total claimed chunks in the given world (case-insensitive, O(1) cached counter).
     */
    public int getWorldClaimCount(String worldName) {
        if (worldName == null || worldName.isBlank()) return 0;
        AtomicInteger counter = worldChunkCounts.get(worldName.toLowerCase());
        return counter != null ? Math.max(0, counter.get()) : 0;
    }

    /**
     * Returns how many chunks a player owns in the given world (case-insensitive, O(1) cached counter).
     */
    public int getPlayerWorldChunkCount(UUID playerId, String worldName) {
        if (playerId == null || worldName == null || worldName.isBlank()) return 0;
        Map<String, AtomicInteger> byWorld = playerWorldChunkCounts.get(playerId);
        if (byWorld == null) return 0;
        AtomicInteger counter = byWorld.get(worldName.toLowerCase());
        return counter != null ? Math.max(0, counter.get()) : 0;
    }

    /**
     * Records a player's latest known username for async-safe placeholder and greeting lookups.
     */
    public void cachePlayerName(UUID playerId, String name) {
        if (playerId != null && name != null && !name.isBlank()) {
            knownOwnerNames.put(playerId, name);
        }
    }

    /**
     * Returns the cached username for a UUID, or null if not yet cached.
     */
    public String getCachedOwnerName(UUID playerId) {
        if (playerId == null) return null;
        return knownOwnerNames.get(playerId);
    }

    private String extractWorldFromKey(String key) {
        if (key == null) return null;
        int lastColon = key.lastIndexOf(':');
        if (lastColon <= 0) return null;
        int secondLastColon = key.lastIndexOf(':', lastColon - 1);
        if (secondLastColon <= 0) return null;
        return key.substring(0, secondLastColon);
    }

    private void incrementCounts(UUID owner, String worldName) {
        if (owner == null || worldName == null) return;
        String lowerWorld = worldName.toLowerCase();
        playerChunkCounts.computeIfAbsent(owner, k -> new AtomicInteger()).incrementAndGet();
        worldChunkCounts.computeIfAbsent(lowerWorld, k -> new AtomicInteger()).incrementAndGet();
        playerWorldChunkCounts.computeIfAbsent(owner, k -> new ConcurrentHashMap<>())
                .computeIfAbsent(lowerWorld, k -> new AtomicInteger()).incrementAndGet();
    }

    private void decrementCounts(UUID owner, String worldName) {
        if (owner == null || worldName == null) return;
        String lowerWorld = worldName.toLowerCase();
        decrementOrRemove(playerChunkCounts, owner);
        decrementOrRemove(worldChunkCounts, lowerWorld);
        Map<String, AtomicInteger> byWorld = playerWorldChunkCounts.get(owner);
        if (byWorld != null) {
            decrementOrRemove(byWorld, lowerWorld);
            if (byWorld.isEmpty()) {
                playerWorldChunkCounts.remove(owner, byWorld);
            }
        }
    }

    private void incrementPlayerCountsOnly(UUID owner, String worldName) {
        if (owner == null || worldName == null) return;
        String lowerWorld = worldName.toLowerCase();
        playerChunkCounts.computeIfAbsent(owner, k -> new AtomicInteger()).incrementAndGet();
        playerWorldChunkCounts.computeIfAbsent(owner, k -> new ConcurrentHashMap<>())
                .computeIfAbsent(lowerWorld, k -> new AtomicInteger()).incrementAndGet();
    }

    private void decrementPlayerCountsOnly(UUID owner, String worldName) {
        if (owner == null || worldName == null) return;
        String lowerWorld = worldName.toLowerCase();
        decrementOrRemove(playerChunkCounts, owner);
        Map<String, AtomicInteger> byWorld = playerWorldChunkCounts.get(owner);
        if (byWorld != null) {
            decrementOrRemove(byWorld, lowerWorld);
            if (byWorld.isEmpty()) {
                playerWorldChunkCounts.remove(owner, byWorld);
            }
        }
    }

    private <K> void decrementOrRemove(Map<K, AtomicInteger> map, K key) {
        AtomicInteger counter = map.get(key);
        if (counter != null && counter.decrementAndGet() <= 0) {
            map.remove(key, counter);
        }
    }

    private void rebuildIndexes() {
        playerChunkCounts.clear();
        worldChunkCounts.clear();
        playerWorldChunkCounts.clear();
        for (Map.Entry<String, UUID> entry : chunkOwners.entrySet()) {
            UUID owner = entry.getValue();
            String worldName = extractWorldFromKey(entry.getKey());
            if (worldName != null) {
                incrementCounts(owner, worldName);
            } else {
                playerChunkCounts.computeIfAbsent(owner, k -> new AtomicInteger()).incrementAndGet();
            }
            if (!knownOwnerNames.containsKey(owner) && org.bukkit.Bukkit.isPrimaryThread()) {
                String name = org.bukkit.Bukkit.getOfflinePlayer(owner).getName();
                if (name != null && !name.isBlank()) {
                    knownOwnerNames.put(owner, name);
                }
            }
        }
    }

    /**
     * Check if a player already has a claim group with the given name.
     */
    public boolean hasClaimName(UUID playerId, String name) {
        for (Map.Entry<String, UUID> entry : chunkOwners.entrySet()) {
            if (entry.getValue().equals(playerId)) {
                String n = chunkNames.getOrDefault(entry.getKey(), "world");
                if (n.equalsIgnoreCase(name)) return true;
            }
        }
        return false;
    }

    /**
     * Returns a copy of all claimed chunks (key -> owner).
     */
    public Map<String, UUID> getClaimedChunks() {
        return new HashMap<>(chunkOwners);
    }

    /**
     * Returns a zero-copy unmodifiable view of the concurrent chunkOwners map.
     */
    public Map<String, UUID> getClaimedChunksView() {
        return Collections.unmodifiableMap(chunkOwners);
    }

    /**
     * Fast-path check indicating whether any claim could have mob-entry enabled.
     */
    public boolean hasAnyMobEntryFlagEnabled() {
        if (getDefaultFlag(FLAG_MOB_ENTRY)) {
            return !chunkOwners.isEmpty();
        }
        for (Map<String, Boolean> flags : claimFlags.values()) {
            if (Boolean.TRUE.equals(flags.get(FLAG_MOB_ENTRY))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Thread-safe total count of claimed chunks without copying the map.
     */
    public int getTotalClaimedChunkCount() {
        return chunkOwners.size();
    }

    // ── Trust operations ──

    private String trustKey(UUID owner, String claimName) {
        return owner.toString() + ":" + claimName.toLowerCase();
    }

    /**
     * Check if a player is trusted on a specific claim group.
     */
    public boolean isTrusted(UUID owner, String claimName, UUID playerId) {
        Set<UUID> trusted = trustedPlayers.get(trustKey(owner, claimName));
        return trusted != null && trusted.contains(playerId);
    }

    /**
     * Add or remove a trusted player on a claim group.
     */
    public void setTrusted(UUID owner, String claimName, UUID playerId, boolean trust) {
        String key = trustKey(owner, claimName);
        Set<UUID> set = trustedPlayers.computeIfAbsent(key, k -> ConcurrentHashMap.newKeySet());
        if (trust) set.add(playerId);
        else set.remove(playerId);
        if (set.isEmpty()) trustedPlayers.remove(key);
    }

    /**
     * Get all trusted player UUIDs for a claim group.
     */
    public Set<UUID> getTrustedPlayers(UUID owner, String claimName) {
        return trustedPlayers.getOrDefault(trustKey(owner, claimName), Collections.emptySet());
    }

    // ── Claim flag operations ──

    /** All known claim flags with their defaults. */
    public static final String FLAG_MOB_GRIEFING = "mob-griefing";
    public static final String FLAG_MOB_SPAWNING = "mob-spawning";
    public static final String FLAG_MOB_ENTRY    = "mob-entry";
    public static final String FLAG_MOB_PROTECTION = "mob-protection";
    public static final String FLAG_EXPLOSIONS   = "explosions";
    public static final String FLAG_PVP          = "pvp";
    public static final String FLAG_FIRE_SPREAD  = "fire-spread";
    public static final String FLAG_GREETING_TITLE = "greeting-title";
    
    public static final String FLAG_INTERACT_CHEST = "interact-chest";
    public static final String FLAG_INTERACT_FURNACE = "interact-furnace";
    public static final String FLAG_INTERACT_STONECUTTER = "interact-stonecutter";
    public static final String FLAG_INTERACT_DOOR = "interact-door";
    public static final String FLAG_INTERACT_REDSTONE = "interact-redstone";
    public static final String FLAG_INTERACT_VILLAGERS = "interact-villagers";

    /** Ordered list for GUI display. */
    public static final String[] ALL_FLAGS = {
        FLAG_MOB_GRIEFING, FLAG_MOB_SPAWNING, FLAG_MOB_ENTRY, FLAG_MOB_PROTECTION, FLAG_EXPLOSIONS, FLAG_PVP, FLAG_FIRE_SPREAD, FLAG_GREETING_TITLE,
        FLAG_INTERACT_CHEST, FLAG_INTERACT_FURNACE, FLAG_INTERACT_STONECUTTER, FLAG_INTERACT_DOOR, FLAG_INTERACT_REDSTONE, FLAG_INTERACT_VILLAGERS
    };

    /** Default values: true = protection enabled / blocked action, false = allowed action */
    public static final Map<String, Boolean> DEFAULT_FLAGS = Map.ofEntries(
        Map.entry(FLAG_MOB_GRIEFING, true),   // block mob griefing by default
        Map.entry(FLAG_MOB_SPAWNING, false),  // allow mob spawning by default
        Map.entry(FLAG_MOB_ENTRY,    false),  // allow all mob entry by default
        Map.entry(FLAG_MOB_PROTECTION, true), // protect non-hostile mobs by default
        Map.entry(FLAG_EXPLOSIONS,   true),   // block explosions by default
        Map.entry(FLAG_PVP,          true),   // block PvP combat by default (safe-zone default)
        Map.entry(FLAG_FIRE_SPREAD,  true),   // block fire spread by default
        Map.entry(FLAG_GREETING_TITLE, true), // show welcome title by default
        Map.entry(FLAG_INTERACT_CHEST, true),      // protect chests by default
        Map.entry(FLAG_INTERACT_FURNACE, true),    // protect furnaces by default
        Map.entry(FLAG_INTERACT_STONECUTTER, true),// protect stonecutters by default
        Map.entry(FLAG_INTERACT_DOOR, true),       // protect doors by default
        Map.entry(FLAG_INTERACT_REDSTONE, true),   // protect redstone (buttons/levers) by default
        Map.entry(FLAG_INTERACT_VILLAGERS, true)   // protect villager trading by default
    );

    /**
     * Purges a specific claim flag across all registered claim groups.
     * When removed, claims will fall back to the server default.
     * @param flag the flag identifier to remove
     * @return the number of claim groups where the flag was removed
     */
    public int removeFlagFromAllClaims(String flag) {
        int count = 0;
        for (Map<String, Boolean> flags : claimFlags.values()) {
            if (flags.remove(flag) != null) {
                count++;
            }
        }
        if (count > 0) {
            saveData();
        }
        return count;
    }

    /**
     * Overrides a specific claim flag value across all registered claim groups.
     * @param flag the flag identifier to set
     * @param value the new boolean state
     * @return the number of claim groups updated
     */
    public int setFlagOnAllClaims(String flag, boolean value) {
        int count = 0;
        Set<String> allKeys = new HashSet<>();
        for (Map.Entry<String, UUID> entry : chunkOwners.entrySet()) {
            String claimName = chunkNames.getOrDefault(entry.getKey(), "world");
            allKeys.add(trustKey(entry.getValue(), claimName));
        }
        for (String key : allKeys) {
            Map<String, Boolean> flags = claimFlags.computeIfAbsent(key, k -> new ConcurrentHashMap<>());
            flags.put(flag, value);
            count++;
        }
        if (count > 0) {
            saveData();
        }
        return count;
    }

    /**
     * Get a claim flag value. Returns the default if not explicitly set.
     */
    public boolean getClaimFlag(UUID owner, String claimName, String flag) {
        Map<String, Boolean> flags = claimFlags.get(trustKey(owner, claimName));
        if (flags != null && flags.containsKey(flag)) return flags.get(flag);
        return getDefaultFlag(flag);
    }

    /**
     * Convenience: check a flag for a specific chunk (looks up owner + claim name).
     */
    public boolean isChunkFlagEnabled(Chunk chunk, String flag) {
        UUID owner = getChunkOwner(chunk);
        if (owner == null) return false;
        String name = getChunkClaimName(chunk);
        if (name == null) return getDefaultFlag(flag);
        return getClaimFlag(owner, name, flag);
    }

    /**
     * Set a claim flag value.
     */
    public void setClaimFlag(UUID owner, String claimName, String flag, boolean value) {
        String key = trustKey(owner, claimName);
        Map<String, Boolean> flags = claimFlags.computeIfAbsent(key, k -> new ConcurrentHashMap<>());
        flags.put(flag, value);
    }

    /**
     * Set an individual claim limit for a player. Set to null or a negative value to remove.
     */
    public void setPlayerLimit(UUID playerId, Integer limit) {
        if (limit == null || limit < 0) {
            playerLimits.remove(playerId);
        } else {
            playerLimits.put(playerId, limit);
        }
    }

    /**
     * Get the player's individual limit if it exists, otherwise return the default limit.
     */
    public int getPlayerLimit(UUID playerId, int defaultLimit) {
        return playerLimits.getOrDefault(playerId, defaultLimit);
    }

    /**
     * Get the default value for a flag.
     * Checks server config.yml under claim-flags.<flag>, falling back to hardcoded DEFAULT_FLAGS.
     */
    public boolean getDefaultFlag(String flag) {
        Boolean cached = defaultFlagCache.get(flag);
        if (cached != null) return cached;
        return DEFAULT_FLAGS.getOrDefault(flag, false);
    }

    // ── Key utilities ──

    public String getChunkKey(Chunk chunk) {
        return chunk.getWorld().getName() + ":" + chunk.getX() + ":" + chunk.getZ();
    }

    public String getChunkKey(String world, int x, int z) {
        return world + ":" + x + ":" + z;
    }

    private ChunkData parseChunkKey(String key) {
        String[] parts = key.split(":");
        if (parts.length < 3) {
            plugin.getLogger().warning("Invalid chunk key: " + key);
            return null;
        }
        try {
            return new ChunkData(parts[0], Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
        } catch (NumberFormatException e) {
            plugin.getLogger().warning("Invalid chunk coords in key: " + key);
            return null;
        }
    }

    // ── Persistence ──

    public void loadData() {
        chunkOwners.clear();
        chunkNames.clear();
        chunkPaidCosts.clear();
        dataConfig = YamlConfiguration.loadConfiguration(dataFile);

        // New format: claims-v2.<key>.owner / claims-v2.<key>.name
        if (dataConfig.contains("claims-v2")) {
            ConfigurationSection section = dataConfig.getConfigurationSection("claims-v2");
            if (section != null) {
                for (String key : section.getKeys(false)) {
                    String owner = section.getString(key + ".owner");
                    String name = section.getString(key + ".name", "world");
                    if (owner != null) {
                        try {
                            chunkOwners.put(key, UUID.fromString(owner));
                            chunkNames.put(key, name);
                            if (section.contains(key + ".paid-cost")) {
                                chunkPaidCosts.put(key, Math.max(0.0, section.getDouble(key + ".paid-cost", 0.0)));
                            }
                        } catch (IllegalArgumentException e) {
                            plugin.getLogger().warning("Invalid UUID in claims-v2: " + key);
                        }
                    }
                }
            }
        }
        // Migrate old format if present and v2 was empty
        else if (dataConfig.contains("claims")) {
            ConfigurationSection section = dataConfig.getConfigurationSection("claims");
            if (section != null) {
                for (String key : section.getKeys(false)) {
                    String ownerStr = section.getString(key);
                    if (ownerStr != null) {
                        try {
                            chunkOwners.put(key, UUID.fromString(ownerStr));
                            chunkNames.put(key, "world");
                        } catch (IllegalArgumentException e) {
                            plugin.getLogger().warning("Invalid UUID in legacy claims: " + key);
                        }
                    }
                }
                plugin.getLogger().info("Migrated " + chunkOwners.size() + " claims from legacy format.");
            }
        }

        // Load trust data
        trustedPlayers.clear();
        if (dataConfig.contains("trusts")) {
            ConfigurationSection trustSection = dataConfig.getConfigurationSection("trusts");
            if (trustSection != null) {
                for (String trustKey : trustSection.getKeys(false)) {
                    List<String> uuids = trustSection.getStringList(trustKey);
                    Set<UUID> set = ConcurrentHashMap.newKeySet();
                    for (String u : uuids) {
                        try { set.add(UUID.fromString(u)); }
                        catch (IllegalArgumentException e) {
                            plugin.getLogger().warning("Invalid trusted UUID in key " + trustKey + ": " + u);
                        }
                    }
                    if (!set.isEmpty()) trustedPlayers.put(trustKey, set);
                }
            }
        }

        // Load claim flags
        claimFlags.clear();
        if (dataConfig.contains("claim-flags")) {
            ConfigurationSection flagSection = dataConfig.getConfigurationSection("claim-flags");
            if (flagSection != null) {
                for (String claimKey : flagSection.getKeys(false)) {
                    ConfigurationSection inner = flagSection.getConfigurationSection(claimKey);
                    if (inner != null) {
                        Map<String, Boolean> flags = new ConcurrentHashMap<>();
                        for (String flag : inner.getKeys(false)) {
                            flags.put(flag, inner.getBoolean(flag));
                        }
                        if (!flags.isEmpty()) claimFlags.put(claimKey, flags);
                    }
                }
            }
        }

        // Load player limits
        playerLimits.clear();
        if (dataConfig.contains("player-limits")) {
            ConfigurationSection limitsSection = dataConfig.getConfigurationSection("player-limits");
            if (limitsSection != null) {
                for (String uuidStr : limitsSection.getKeys(false)) {
                    try {
                        UUID uuid = UUID.fromString(uuidStr);
                        int limit = limitsSection.getInt(uuidStr);
                        playerLimits.put(uuid, limit);
                    } catch (IllegalArgumentException e) {
                        plugin.getLogger().warning("Invalid UUID in player-limits: " + uuidStr);
                    }
                }
            }
        }

        // Load claim marketplace prices
        claimPrices.clear();
        if (dataConfig.contains("claim-prices")) {
            ConfigurationSection priceSection = dataConfig.getConfigurationSection("claim-prices");
            if (priceSection != null) {
                for (String key : priceSection.getKeys(false)) {
                    double price = priceSection.getDouble(key, 0.0);
                    if (Double.isFinite(price) && price > 0.0) {
                        claimPrices.put(key, price);
                    }
                }
            }
        }

        rebuildIndexes();
    }

    public void saveData() {
        DataSnapshot snapshot = captureSnapshot();
        if (plugin != null && !plugin.isEnabled()) {
            writeSnapshotAtomically(snapshot);
            return;
        }
        saveExecutor.submit(() -> writeSnapshotAtomically(snapshot));
    }

    /**
     * Synchronously captures and atomically persists claim data to disk.
     */
    public void saveDataSync() {
        writeSnapshotAtomically(captureSnapshot());
    }

    /**
     * Flushes pending asynchronous saves and performs a final synchronous atomic save on disable.
     */
    public void shutdown() {
        saveExecutor.shutdown();
        try {
            saveExecutor.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        saveDataSync();
    }

    private DataSnapshot captureSnapshot() {
        Map<String, UUID> ownersCopy = new HashMap<>(chunkOwners);
        Map<String, String> namesCopy = new HashMap<>(chunkNames);
        Map<String, List<String>> trustsCopy = new HashMap<>();
        for (Map.Entry<String, Set<UUID>> entry : trustedPlayers.entrySet()) {
            List<String> uuids = new ArrayList<>(entry.getValue().size());
            for (UUID u : entry.getValue()) {
                uuids.add(u.toString());
            }
            trustsCopy.put(entry.getKey(), uuids);
        }
        Map<String, Map<String, Boolean>> flagsCopy = new HashMap<>();
        for (Map.Entry<String, Map<String, Boolean>> entry : claimFlags.entrySet()) {
            flagsCopy.put(entry.getKey(), new HashMap<>(entry.getValue()));
        }
        Map<UUID, Integer> limitsCopy = new HashMap<>(playerLimits);
        Map<String, Double> pricesCopy = new HashMap<>(claimPrices);
        Map<String, Double> paidCostsCopy = new HashMap<>(chunkPaidCosts);
        return new DataSnapshot(ownersCopy, namesCopy, trustsCopy, flagsCopy, limitsCopy, pricesCopy, paidCostsCopy);
    }

    private void writeSnapshotAtomically(DataSnapshot snapshot) {
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<String, UUID> entry : snapshot.owners.entrySet()) {
            String key = entry.getKey();
            yaml.set("claims-v2." + key + ".owner", entry.getValue().toString());
            yaml.set("claims-v2." + key + ".name", snapshot.names.getOrDefault(key, "world"));
            Double paidCost = snapshot.paidCosts.get(key);
            if (paidCost != null) {
                yaml.set("claims-v2." + key + ".paid-cost", paidCost);
            }
        }
        for (Map.Entry<String, List<String>> entry : snapshot.trusts.entrySet()) {
            yaml.set("trusts." + entry.getKey(), entry.getValue());
        }
        for (Map.Entry<String, Map<String, Boolean>> entry : snapshot.flags.entrySet()) {
            for (Map.Entry<String, Boolean> flag : entry.getValue().entrySet()) {
                yaml.set("claim-flags." + entry.getKey() + "." + flag.getKey(), flag.getValue());
            }
        }
        for (Map.Entry<UUID, Integer> entry : snapshot.limits.entrySet()) {
            yaml.set("player-limits." + entry.getKey().toString(), entry.getValue());
        }
        for (Map.Entry<String, Double> entry : snapshot.prices.entrySet()) {
            yaml.set("claim-prices." + entry.getKey(), entry.getValue());
        }

        try {
            File parent = dataFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            Path targetPath = dataFile.toPath();
            Path tempPath = targetPath.resolveSibling(dataFile.getName() + ".tmp");
            Files.writeString(tempPath, yaml.saveToString(), StandardCharsets.UTF_8);
            try {
                Files.move(tempPath, targetPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tempPath, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            if (plugin != null) {
                plugin.getLogger().severe("Could not save chunk claim data: " + e.getMessage());
            }
        }
    }

    private record DataSnapshot(
            Map<String, UUID> owners,
            Map<String, String> names,
            Map<String, List<String>> trusts,
            Map<String, Map<String, Boolean>> flags,
            Map<UUID, Integer> limits,
            Map<String, Double> prices,
            Map<String, Double> paidCosts
    ) {}
}

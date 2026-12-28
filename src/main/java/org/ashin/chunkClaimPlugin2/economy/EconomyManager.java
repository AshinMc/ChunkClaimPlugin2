package org.ashin.chunkClaimPlugin2.economy;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.UUID;

/**
 * Manages economy integrations (Vault, Physical Item, or None), pricing logic, and offline payout delivery.
 */
public class EconomyManager {
    private final JavaPlugin plugin;
    private EconomyProvider provider;
    private boolean enabled;
    private int freeClaims;
    private double costPerChunk;
    private double costIncreasePerChunk;
    private double refundPercentage;

    private final File pendingFile;
    private YamlConfiguration pendingConfig;

    public EconomyManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.pendingFile = new File(plugin.getDataFolder(), "pending_economy.yml");
        loadPendingConfig();
        reload();
    }

    public void reload() {
        FileConfiguration config = plugin.getConfig();
        this.enabled = config.getBoolean("economy.enabled", false);
        int rawFree = config.getInt("economy.free-claims", 0);
        double rawCost = config.getDouble("economy.cost-per-chunk", 0.0);
        double rawIncrease = config.getDouble("economy.cost-increase-per-chunk", 0.0);
        double rawRefund = config.getDouble("economy.unclaim-refund-percentage", 0.0);

        this.freeClaims = Math.max(0, rawFree);
        this.costPerChunk = Double.isFinite(rawCost) ? Math.max(0.0, rawCost) : 0.0;
        this.costIncreasePerChunk = Double.isFinite(rawIncrease) ? Math.max(0.0, rawIncrease) : 0.0;
        this.refundPercentage = Double.isFinite(rawRefund) ? Math.max(0.0, Math.min(100.0, rawRefund)) : 0.0;

        if (rawFree < 0 || rawCost < 0.0 || rawIncrease < 0.0 || rawRefund < 0.0 || rawRefund > 100.0) {
            plugin.getLogger().warning("Clamped out-of-range economy settings in config.yml (free-claims>=0, costs>=0, refund 0-100%).");
        }

        if (!enabled) {
            this.provider = new NoopEconomyProvider();
            return;
        }

        String mode = org.ashin.chunkClaimPlugin2.config.ConfigMigrator
                .getNonBlankString(config, "economy.mode", "AUTO").toUpperCase();

        if ("VAULT".equals(mode) || "AUTO".equals(mode)) {
            if (Bukkit.getPluginManager().isPluginEnabled("Vault")) {
                RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
                if (rsp != null && rsp.getProvider() != null) {
                    this.provider = new VaultEconomyProvider(rsp.getProvider());
                    plugin.getLogger().info("Economy hooked into Vault provider: " + rsp.getProvider().getName());
                    return;
                }
            }
            if ("VAULT".equals(mode)) {
                plugin.getLogger().warning("Vault economy mode requested, but no Vault provider was found. Disabling economy transactions until Vault is ready.");
                this.provider = new NoopEconomyProvider();
                return;
            }
        }

        // ITEM mode (or AUTO fallback when Vault isn't present)
        String matName = org.ashin.chunkClaimPlugin2.config.ConfigMigrator
                .getNonBlankString(config, "economy.item.material", "GOLD_INGOT");
        Material mat = Material.matchMaterial(matName);
        if (mat == null || !mat.isItem() || mat.isAir()) {
            plugin.getLogger().severe("Invalid economy.item.material '" + matName + "' (must be a valid holdable item, not AIR or a non-item block). Falling back to GOLD_INGOT.");
            mat = Material.GOLD_INGOT;
        }

        String legacyDisplay = org.ashin.chunkClaimPlugin2.config.ConfigMigrator
                .getNonBlankString(config, "economy.item.display-name", "Gold");
        String singularName = org.ashin.chunkClaimPlugin2.config.ConfigMigrator
                .getNonBlankString(config, "economy.item.singular-name", legacyDisplay);
        String pluralName = org.ashin.chunkClaimPlugin2.config.ConfigMigrator
                .getNonBlankString(config, "economy.item.plural-name",
                        config.contains("economy.item.singular-name") ? singularName : null);
        boolean convertBlocks = config.getBoolean("economy.item.convert-blocks", true);

        this.provider = new ItemEconomyProvider(mat, singularName, pluralName, convertBlocks, (offlinePlayer, amount) -> {
            addPendingPayment(offlinePlayer.getUniqueId(), amount, "Claim Sale");
        });
        plugin.getLogger().info("Using Physical Item economy with " + mat.name() + " (" + singularName + "/" + pluralName + ")");
    }

    public boolean isEconomyEnabled() {
        return enabled && provider != null && provider.isAvailable();
    }

    public EconomyProvider getProvider() {
        return provider != null ? provider : new NoopEconomyProvider();
    }

    /**
     * Calculates the cost to claim or expand a chunk based on player's current count of owned chunks.
     */
    public double getClaimCost(int currentOwnedChunks) {
        return getClaimCost(currentOwnedChunks, 0);
    }

    /**
     * Calculates the cost to claim or expand a chunk while preventing selective free-chunk
     * unclaiming from resetting the player's free starter tier while holding paid chunks.
     */
    public double getClaimCost(int currentOwnedChunks, int ownedPaidChunks) {
        if (!isEconomyEnabled()) return 0.0;
        int effectiveOwned = (ownedPaidChunks > 0)
                ? Math.max(currentOwnedChunks, freeClaims + ownedPaidChunks)
                : currentOwnedChunks;
        if (effectiveOwned < freeClaims) return 0.0;
        int paidCount = effectiveOwned - freeClaims;
        double cost = costPerChunk + (paidCount * costIncreasePerChunk);
        return Double.isFinite(cost) ? Math.max(0.0, cost) : 0.0;
    }

    /**
     * Calculates the refund amount for unclaiming a number of chunks.
     */
    public double getUnclaimRefund(int currentOwnedChunks, int chunksToUnclaim) {
        if (!isEconomyEnabled() || refundPercentage <= 0.0 || chunksToUnclaim <= 0) return 0.0;
        double totalRefund = 0.0;
        for (int i = 0; i < chunksToUnclaim; i++) {
            int chunkIndex = currentOwnedChunks - 1 - i;
            if (chunkIndex >= freeClaims) {
                int paidIndex = chunkIndex - freeClaims;
                double chunkCost = costPerChunk + (paidIndex * costIncreasePerChunk);
                totalRefund += chunkCost * (refundPercentage / 100.0);
            }
        }
        return Math.max(0.0, totalRefund);
    }

    /**
     * Calculates unclaim refunds using tracked actual purchase cost per chunk where present
     * (preventing progressive refund arbitrage on traded/free claims), falling back to the
     * theoretical formula only for legacy untracked chunks.
     */
    public double getUnclaimRefundForTracked(java.util.List<Double> trackedCosts, int currentOwnedChunks) {
        if (!isEconomyEnabled() || refundPercentage <= 0.0 || trackedCosts == null || trackedCosts.isEmpty()) {
            return 0.0;
        }
        double totalRefund = 0.0;
        int legacyCount = 0;
        for (Double paid : trackedCosts) {
            if (paid != null) {
                if (Double.isFinite(paid) && paid > 0.0) {
                    totalRefund += paid * (refundPercentage / 100.0);
                }
            } else {
                legacyCount++;
            }
        }
        if (legacyCount > 0) {
            totalRefund += getUnclaimRefund(currentOwnedChunks, legacyCount);
        }
        return Double.isFinite(totalRefund) ? Math.max(0.0, totalRefund) : 0.0;
    }

    // ── Pending payment storage for offline sales ──

    private void loadPendingConfig() {
        if (!pendingFile.exists()) {
            try {
                pendingFile.createNewFile();
            } catch (IOException ignored) {}
        }
        this.pendingConfig = YamlConfiguration.loadConfiguration(pendingFile);
    }

    public void addPendingPayment(UUID playerUUID, double amount, String source) {
        double current = pendingConfig.getDouble("pending." + playerUUID.toString() + ".amount", 0.0);
        pendingConfig.set("pending." + playerUUID.toString() + ".amount", current + amount);
        pendingConfig.set("pending." + playerUUID.toString() + ".source", source);
        savePendingConfig();
    }

    public boolean deliverPendingPayments(Player player) {
        if (player == null) return false;
        String key = "pending." + player.getUniqueId().toString();
        if (!pendingConfig.contains(key + ".amount")) return false;

        double amount = pendingConfig.getDouble(key + ".amount", 0.0);
        // Clear pending entry BEFORE depositing so any remaining inventory overflow re-queues cleanly
        pendingConfig.set(key, null);
        savePendingConfig();

        if (amount > 0) {
            player.sendMessage(org.bukkit.ChatColor.GREEN + "[CCP] Delivering " + org.bukkit.ChatColor.YELLOW +
                    provider.format(amount) + org.bukkit.ChatColor.GREEN + " from pending economy payouts.");
            if (provider instanceof ItemEconomyProvider itemProvider) {
                itemProvider.giveItems(player, (int) Math.round(amount));
            } else if (provider instanceof VaultEconomyProvider vaultProvider) {
                vaultProvider.deposit(player, amount);
            }
        }
        return true;
    }

    private void savePendingConfig() {
        try {
            pendingConfig.save(pendingFile);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save pending_economy.yml: " + e.getMessage());
        }
    }
}

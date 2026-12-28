package org.ashin.chunkClaimPlugin2;

import org.ashin.chunkClaimPlugin2.commands.*;
import org.ashin.chunkClaimPlugin2.economy.EconomyManager;
import org.ashin.chunkClaimPlugin2.listeners.AdminSettingsGUIListener;
import org.ashin.chunkClaimPlugin2.listeners.ChunkProtectionListener;
import org.ashin.chunkClaimPlugin2.listeners.ItemClaimListener;
import org.ashin.chunkClaimPlugin2.listeners.PlayerJoinLocaleListener;
import org.ashin.chunkClaimPlugin2.listeners.SettingsGUIListener;
import org.ashin.chunkClaimPlugin2.managers.ChunkManager;
import org.ashin.chunkClaimPlugin2.managers.MessageManager;
import org.bukkit.plugin.java.JavaPlugin;

public final class ChunkClaimPlugin2 extends JavaPlugin {

    private static ChunkClaimPlugin2 instance;
    private ChunkManager chunkManager;
    private MessageManager messageManager;
    private EconomyManager economyManager;
    private VisualizeChunkCommand visualizeChunkCommand;
    private org.ashin.chunkClaimPlugin2.input.TextInputService textInputService;
    private org.ashin.chunkClaimPlugin2.input.ClaimPromptHandler claimPromptHandler;
    private org.ashin.chunkClaimPlugin2.listeners.PlayerMoveListener playerMoveListener;

    public static ChunkClaimPlugin2 getInstance() {
        return instance;
    }

    public ChunkManager getChunkManager() {
        return chunkManager;
    }

    public MessageManager getMessageManager() {
        return messageManager;
    }

    public EconomyManager getEconomyManager() {
        return economyManager;
    }

    public org.ashin.chunkClaimPlugin2.input.TextInputService getTextInputService() {
        return textInputService;
    }

    public org.ashin.chunkClaimPlugin2.input.ClaimPromptHandler getClaimPromptHandler() {
        return claimPromptHandler;
    }

    /**
     * Reloads config.yml, localization bundles, cached manager/listener configs, and the economy engine cleanly.
     */
    public void reloadPluginConfig() {
        reloadConfig();
        if (chunkManager != null) {
            chunkManager.reloadConfigCache();
        }
        if (messageManager != null) {
            messageManager.reloadLocales();
        }
        if (economyManager != null) {
            economyManager.reload();
        }
        if (playerMoveListener != null) {
            playerMoveListener.reloadConfigCache();
        }
    }

    public void refreshGreetingCache() {
        if (playerMoveListener != null) {
            playerMoveListener.reloadConfigCache();
        }
    }

    @Override
    public void onEnable() {
        instance = this;
        // Initialize and migrate config from older versions if needed
        org.ashin.chunkClaimPlugin2.config.ConfigMigrator.migrate(this);

        // Initialize managers
        chunkManager = new ChunkManager(this);
        messageManager = new MessageManager(this);
        economyManager = new EconomyManager(this);
        textInputService = new org.ashin.chunkClaimPlugin2.input.TextInputService();
        claimPromptHandler = new org.ashin.chunkClaimPlugin2.input.ClaimPromptHandler(
                this, chunkManager, messageManager, economyManager, textInputService);

        // Initialize public Developer API
        org.ashin.chunkClaimPlugin2.api.ChunkClaimAPI.init(chunkManager);

        // Register commands
        registerCommands();

        // Register PlaceholderAPI expansion if available
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            new org.ashin.chunkClaimPlugin2.placeholders.ChunkClaimExpansion(this, chunkManager, economyManager).register();
            getLogger().info("Hooked into PlaceholderAPI successfully!");
        }

        getLogger().info("ChunkClaimPlugin2 has been enabled!");

        // Register listeners
        ChunkProtectionListener protectionListener = new ChunkProtectionListener(this, chunkManager, messageManager);
        getServer().getPluginManager().registerEvents(protectionListener, this);
        protectionListener.registerDynamicMountListener();
        getServer().getPluginManager().registerEvents(new PlayerJoinLocaleListener(messageManager, economyManager, chunkManager), this);
        getServer().getPluginManager().registerEvents(new SettingsGUIListener(this, chunkManager, messageManager, economyManager, textInputService, claimPromptHandler), this);
        getServer().getPluginManager().registerEvents(new AdminSettingsGUIListener(this, chunkManager, messageManager), this);
        getServer().getPluginManager().registerEvents(new ItemClaimListener(this, chunkManager, messageManager, economyManager), this);
        this.playerMoveListener = new org.ashin.chunkClaimPlugin2.listeners.PlayerMoveListener(this, chunkManager, messageManager, economyManager);
        getServer().getPluginManager().registerEvents(this.playerMoveListener, this);
        getServer().getPluginManager().registerEvents(new org.ashin.chunkClaimPlugin2.listeners.ChatRenameListener(this, chunkManager, messageManager, economyManager, textInputService), this);
    }

    @Override
    public void onDisable() {
        if (textInputService != null) {
            textInputService.clearAll();
        }
        if (visualizeChunkCommand != null) {
            visualizeChunkCommand.stopAll();
        }
        // Save claimed chunks data cleanly and flush async writes
        if (chunkManager != null) {
            chunkManager.shutdown();
        }

        getLogger().info("ChunkClaimPlugin2 has been disabled!");
    }

    private void registerCommands() {
        ClaimNameTabCompleter claimNameCompleter = new ClaimNameTabCompleter(chunkManager);
        getCommand("claimchunk").setExecutor(new ClaimChunkCommand(this, chunkManager, messageManager, economyManager));
        getCommand("unclaimchunk").setExecutor(new UnclaimChunkCommand(this, chunkManager, messageManager, economyManager));
        getCommand("unclaimchunk").setTabCompleter(claimNameCompleter);
        getCommand("checkchunk").setExecutor(new CheckChunkCommand(chunkManager, messageManager));
        getCommand("infochunk").setExecutor(new InfoChunkCommand(chunkManager, messageManager));
        this.visualizeChunkCommand = new VisualizeChunkCommand(this, chunkManager, messageManager);
        getCommand("visualizechunk").setExecutor(visualizeChunkCommand);
        getCommand("visualizechunk").setTabCompleter(claimNameCompleter);
        getCommand("chunkexpand").setExecutor(new ChunkExpandCommand(this, chunkManager, messageManager, economyManager));
        getCommand("chunkexpand").setTabCompleter(claimNameCompleter);

        // Marketplace command
        ClaimTradeCommand tradeCmd = new ClaimTradeCommand(this, chunkManager, messageManager, economyManager);
        if (getCommand("claimtrade") != null) {
            getCommand("claimtrade").setExecutor(tradeCmd);
            getCommand("claimtrade").setTabCompleter(tradeCmd);
        }

        // Language command for per-player locale
        ChunkLangCommand langCmd = new ChunkLangCommand(messageManager);
        if (getCommand("chunklang") != null) {
            getCommand("chunklang").setExecutor(langCmd);
            getCommand("chunklang").setTabCompleter(langCmd);
        }

        if (getCommand("chunksettings") != null) {
            ChunkSettingsCommand settingsCmd = new ChunkSettingsCommand(this, chunkManager, messageManager, economyManager, claimPromptHandler);
            getCommand("chunksettings").setExecutor(settingsCmd);
            getCommand("chunksettings").setTabCompleter(settingsCmd);
        }
        if (getCommand("chunktp") != null) {
            getCommand("chunktp").setExecutor(new ChunkTeleportCommand(chunkManager, messageManager));
            getCommand("chunktp").setTabCompleter(claimNameCompleter);
        }
        if (getCommand("chunkadmin") != null) {
            ChunkAdminCommand adminCmd = new ChunkAdminCommand(this, chunkManager, messageManager);
            getCommand("chunkadmin").setExecutor(adminCmd);
            getCommand("chunkadmin").setTabCompleter(adminCmd);
        }
    }
}
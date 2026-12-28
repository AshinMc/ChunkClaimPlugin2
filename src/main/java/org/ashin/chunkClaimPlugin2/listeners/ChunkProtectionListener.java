package org.ashin.chunkClaimPlugin2.listeners;

import org.ashin.chunkClaimPlugin2.managers.ChunkManager;
import org.ashin.chunkClaimPlugin2.managers.MessageManager;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.UUID;

public class ChunkProtectionListener implements Listener {
    private final JavaPlugin plugin;
    private final ChunkManager chunkManager;
    private final MessageManager messages;

    public ChunkProtectionListener(JavaPlugin plugin, ChunkManager chunkManager, MessageManager messages) {
        this.plugin = plugin;
        this.chunkManager = chunkManager;
        this.messages = messages;
        startMobEntryTask();
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        checkModifyOrCancel(event.getPlayer(), event.getBlock().getChunk(), event, "block-break", "deny-break", "deny-wilderness-break");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (!checkModifyOrCancel(event.getPlayer(), event.getBlock().getChunk(), event, "block-place", "deny-place", "deny-wilderness-place")) {
            return;
        }
        if (event instanceof org.bukkit.event.block.BlockMultiPlaceEvent multi) {
            for (org.bukkit.block.BlockState state : multi.getReplacedBlockStates()) {
                if (!checkModifyOrCancel(event.getPlayer(), state.getChunk(), event, "block-place", "deny-place", "deny-wilderness-place")) {
                    return;
                }
            }
        }
    }

    /**
     * Prevents untrusted visitors from stealing books from lecterns even if interact-stonecutter is disabled.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTakeLecternBook(org.bukkit.event.player.PlayerTakeLecternBookEvent event) {
        checkModifyOrCancel(event.getPlayer(), event.getLectern().getChunk(), event, "block-interact", "deny-interact", "deny-wilderness-interact");
    }

    /**
     * Prevents untrusted visitors from editing text on existing or newly placed signs and hanging signs (1.20+).
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSignChange(org.bukkit.event.block.SignChangeEvent event) {
        checkModifyOrCancel(event.getPlayer(), event.getBlock().getChunk(), event, "block-place", "deny-interact", "deny-wilderness-place");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        checkModifyOrCancel(event.getPlayer(), event.getBlock().getChunk(), event, "block-buckets", "deny-place", "deny-wilderness-place");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        checkModifyOrCancel(event.getPlayer(), event.getBlock().getChunk(), event, "block-buckets", "deny-break", "deny-wilderness-break");
    }

    /**
     * Prevents untrusted visitors from scooping claimed aquatic/bucketable mobs (axolotls, tadpoles, fish) into buckets.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerBucketEntity(org.bukkit.event.player.PlayerBucketEntityEvent event) {
        checkModifyOrCancel(event.getPlayer(), event.getEntity().getLocation().getChunk(), event, "deny-entity");
    }

    /**
     * Prevents untrusted visitors from shearing claimed sheep, mooshrooms, or snow golems.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerShearEntity(org.bukkit.event.player.PlayerShearEntityEvent event) {
        checkModifyOrCancel(event.getPlayer(), event.getEntity().getLocation().getChunk(), event, "deny-entity");
    }

    /**
     * Covers PlayerInteractAtEntityEvent (separate Bukkit HandlerList from PlayerInteractEntityEvent).
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerInteractAtEntity(org.bukkit.event.player.PlayerInteractAtEntityEvent event) {
        Entity clicked = event.getRightClicked();
        if (clicked instanceof Player || isHostileMob(clicked) || clicked instanceof org.bukkit.entity.AbstractVillager) {
            return;
        }
        checkModifyOrCancel(event.getPlayer(), clicked.getLocation().getChunk(), event, "deny-interact");
    }

    /**
     * Prevents dispensers outside a claim from dispensing liquids, TNT, vehicles, shulker boxes,
     * or bone meal across chunk borders into a protected claim owned by someone else.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockDispense(org.bukkit.event.block.BlockDispenseEvent event) {
        org.bukkit.block.Block dispenser = event.getBlock();
        if (!(dispenser.getBlockData() instanceof org.bukkit.block.data.Directional directional)) {
            return;
        }
        org.bukkit.block.Block target = dispenser.getRelative(directional.getFacing());
        if ((dispenser.getX() >> 4) == (target.getX() >> 4) && (dispenser.getZ() >> 4) == (target.getZ() >> 4)) {
            return;
        }
        UUID targetOwner = chunkManager.getChunkOwner(target.getChunk());
        UUID sourceOwner = chunkManager.getChunkOwner(dispenser.getChunk());
        if (targetOwner != null) {
            if (!targetOwner.equals(sourceOwner)) {
                event.setCancelled(true);
            }
        } else if (sourceOwner != null && chunkManager.isWildernessProtected(target.getWorld(), "block-outward-spread")) {
            event.setCancelled(true);
        }
    }

    /**
     * Prevents dry sponges placed outside a claim from absorbing water inside a claimed chunk.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSpongeAbsorb(org.bukkit.event.block.SpongeAbsorbEvent event) {
        UUID spongeOwner = chunkManager.getChunkOwner(event.getBlock().getChunk());
        boolean blockOutward = chunkManager.isWildernessProtected(event.getBlock().getWorld(), "block-outward-spread");
        event.getBlocks().removeIf(state -> {
            UUID targetOwner = chunkManager.getChunkOwner(state.getChunk());
            if (targetOwner != null) {
                return !targetOwner.equals(spongeOwner);
            }
            return spongeOwner != null && blockOutward;
        });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent event) {
        org.bukkit.block.Block from = event.getBlock();
        org.bukkit.block.Block to = event.getToBlock();
        if ((from.getX() >> 4) == (to.getX() >> 4) && (from.getZ() >> 4) == (to.getZ() >> 4)) {
            return;
        }
        UUID toOwner = chunkManager.getChunkOwner(to.getChunk());
        UUID fromOwner = chunkManager.getChunkOwner(from.getChunk());
        if (toOwner != null) {
            if (!toOwner.equals(fromOwner)) {
                event.setCancelled(true);
            }
        } else if (fromOwner != null && chunkManager.isWildernessProtected(to.getWorld(), "block-outward-spread")) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (shouldCancelPiston(event.getBlock(), event.getBlocks(), event.getDirection(), true)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (shouldCancelPiston(event.getBlock(), event.getBlocks(), event.getDirection(), false)) {
            event.setCancelled(true);
        }
    }

    private boolean shouldCancelPiston(org.bukkit.block.Block pistonBlock, java.util.List<org.bukkit.block.Block> movedBlocks,
                                       org.bukkit.block.BlockFace direction, boolean isExtend) {
        UUID pistonOwner = chunkManager.getChunkOwner(pistonBlock.getChunk());
        boolean blockOutward = pistonOwner != null && chunkManager.isWildernessProtected(pistonBlock.getWorld(), "block-outward-spread");

        // Check piston head reach into adjacent block when extending
        if (isExtend) {
            org.bukkit.block.Block headTarget = pistonBlock.getRelative(direction);
            UUID headOwner = chunkManager.getChunkOwner(headTarget.getChunk());
            if ((headOwner != null && !headOwner.equals(pistonOwner)) || (headOwner == null && blockOutward)) {
                return true;
            }
        }

        for (org.bukkit.block.Block b : movedBlocks) {
            UUID blockOwner = chunkManager.getChunkOwner(b.getChunk());
            if ((blockOwner != null && !blockOwner.equals(pistonOwner)) || (blockOwner == null && blockOutward)) {
                return true;
            }
            org.bukkit.block.Block dest = b.getRelative(direction);
            UUID destOwner = chunkManager.getChunkOwner(dest.getChunk());
            if ((destOwner != null && !destOwner.equals(pistonOwner)) || (destOwner == null && blockOutward)) {
                return true;
            }
        }
        return false;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getClickedBlock() == null) {
            return;
        }

        // Check boat/minecart placement before block interaction flags
        if (event.getAction() == org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK && event.getItem() != null) {
            String itemName = event.getItem().getType().name();
            if (isVehicleItem(itemName)) {
                Chunk clickedChunk = event.getClickedBlock().getChunk();
                Chunk placeChunk = event.getClickedBlock().getRelative(event.getBlockFace()).getChunk();
                if (!canModifyChunk(event.getPlayer(), clickedChunk) || !canModifyChunk(event.getPlayer(), placeChunk)) {
                    event.setCancelled(true);
                    if (messages.isMessageEnabled("deny-place")) {
                        event.getPlayer().sendMessage(messages.getFor(event.getPlayer().getUniqueId(), "deny-place"));
                    }
                    return;
                }
            }
        }

        if (canModifyChunk(event.getPlayer(), event.getClickedBlock().getChunk(), "block-interact")) {
            return;
        }

        Chunk chunk = event.getClickedBlock().getChunk();
        boolean isWilderness = !chunkManager.isChunkClaimed(chunk);
        String name = event.getClickedBlock().getType().name();
        org.bukkit.event.block.Action action = event.getAction();
        boolean isPhysical = action == org.bukkit.event.block.Action.PHYSICAL;

        // Wilderness Plot Mode interaction block
        if (isWilderness) {
            if (!isPhysical && (isUnconditionalInteractBlocked(name, event.getItem() != null ? event.getItem().getType().name() : "")
                    || resolveInteractionFlag(name) != null)) {
                event.setCancelled(true);
                if (messages.isMessageEnabled("deny-interact")) {
                    event.getPlayer().sendMessage(messages.getFor(event.getPlayer().getUniqueId(), "deny-wilderness-interact"));
                }
            }
            return;
        }

        // Unconditionally block left-click dragon egg teleport and right-click block-modifying tools/states
        if (action == org.bukkit.event.block.Action.LEFT_CLICK_BLOCK && name.equals("DRAGON_EGG")) {
            event.setCancelled(true);
            if (messages.isMessageEnabled("deny-break")) {
                event.getPlayer().sendMessage(messages.getFor(event.getPlayer().getUniqueId(), "deny-break"));
            }
            return;
        }
        if (action == org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK) {
            String itemName = event.getItem() != null ? event.getItem().getType().name() : "";
            if (isUnconditionalInteractBlocked(name, itemName)) {
                event.setCancelled(true);
                if (messages.isMessageEnabled("deny-interact")) {
                    event.getPlayer().sendMessage(messages.getFor(event.getPlayer().getUniqueId(), "deny-interact"));
                }
                return;
            }
        }

        boolean blockIt = false;
        if (isPhysical) {
            if (name.equals("FARMLAND") || name.equals("TURTLE_EGG") || name.equals("SNIFFER_EGG")) {
                blockIt = true;
            } else if (name.endsWith("_PRESSURE_PLATE") || name.equals("TRIPWIRE")) {
                blockIt = chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_INTERACT_REDSTONE);
            }
        } else {
            String requiredFlag = resolveInteractionFlag(name);
            if (requiredFlag != null) {
                blockIt = chunkManager.isChunkFlagEnabled(chunk, requiredFlag);
            }
        }

        if (blockIt) {
            event.setCancelled(true);
            if (!isPhysical && messages.isMessageEnabled("deny-interact")) {
                event.getPlayer().sendMessage(messages.getFor(event.getPlayer().getUniqueId(), "deny-interact"));
            }
        }
    }

    private boolean isUnconditionalInteractBlocked(String blockName, String itemName) {
        if (blockName.equals("REDSTONE_WIRE") || blockName.equals("CANDLE") || blockName.endsWith("_CANDLE")
                || blockName.endsWith("_BED")) {
            return true;
        }
        if (itemName.isEmpty()) return false;

        boolean isAxe = itemName.endsWith("_AXE");
        if (isAxe && (blockName.endsWith("_LOG") || blockName.endsWith("_WOOD")
                || blockName.endsWith("_STEM") || blockName.endsWith("_HYPHAE")
                || blockName.equals("BAMBOO_BLOCK") || blockName.contains("COPPER"))) {
            return true;
        }
        boolean isShovel = itemName.endsWith("_SHOVEL");
        if (isShovel && (blockName.equals("GRASS_BLOCK") || blockName.equals("DIRT")
                || blockName.equals("COARSE_DIRT") || blockName.equals("ROOTED_DIRT")
                || blockName.equals("PODZOL") || blockName.equals("MYCELIUM")
                || blockName.equals("CAMPFIRE") || blockName.equals("SOUL_CAMPFIRE"))) {
            return true;
        }
        boolean isHoe = itemName.endsWith("_HOE");
        if (isHoe && (blockName.equals("GRASS_BLOCK") || blockName.equals("DIRT")
                || blockName.equals("COARSE_DIRT") || blockName.equals("ROOTED_DIRT")
                || blockName.equals("DIRT_PATH"))) {
            return true;
        }
        if (itemName.equals("HONEYCOMB") && (blockName.contains("COPPER") || blockName.endsWith("_SIGN") || blockName.endsWith("_HANGING_SIGN"))) {
            return true;
        }
        if ((itemName.equals("SHEARS") || itemName.equals("GLASS_BOTTLE"))
                && (blockName.equals("BEEHIVE") || blockName.equals("BEE_NEST") || blockName.equals("PUMPKIN"))) {
            return true;
        }
        if ((itemName.equals("FLINT_AND_STEEL") || itemName.equals("FIRE_CHARGE"))
                && (blockName.equals("TNT") || blockName.equals("CAMPFIRE") || blockName.equals("SOUL_CAMPFIRE")
                || blockName.equals("CANDLE") || blockName.endsWith("_CANDLE"))) {
            return true;
        }
        if (itemName.equals("BONE_MEAL") || itemName.equals("GLOW_INK_SAC") || itemName.equals("INK_SAC") || itemName.endsWith("_DYE")) {
            return true;
        }
        return false;
    }

    private boolean isVehicleItem(String itemName) {
        return itemName.endsWith("_BOAT") || itemName.endsWith("_RAFT") || itemName.endsWith("MINECART");
    }

    private String resolveInteractionFlag(String typeName) {
        return switch (typeName) {
            case "CHEST", "TRAPPED_CHEST", "BARREL", "ENDER_CHEST", "SHULKER_BOX",
                 "HOPPER", "DROPPER", "DISPENSER", "BREWING_STAND", "ANVIL", "CHIPPED_ANVIL", "DAMAGED_ANVIL",
                 "CAULDRON", "WATER_CAULDRON", "LAVA_CAULDRON", "POWDER_SNOW_CAULDRON",
                 "COMPOSTER", "CAKE", "SWEET_BERRY_BUSH", "DRAGON_EGG",
                 "CHISELED_BOOKSHELF", "DECORATED_POT", "JUKEBOX", "FLOWER_POT", "BEACON" ->
                ChunkManager.FLAG_INTERACT_CHEST;
            case "FURNACE", "BLAST_FURNACE", "SMOKER", "CAMPFIRE", "SOUL_CAMPFIRE" ->
                ChunkManager.FLAG_INTERACT_FURNACE;
            case "STONECUTTER", "CRAFTING_TABLE", "CARTOGRAPHY_TABLE", "SMITHING_TABLE",
                 "GRINDSTONE", "LOOM", "LECTERN", "ENCHANTING_TABLE", "CRAFTER" ->
                ChunkManager.FLAG_INTERACT_STONECUTTER;
            case "LEVER", "REPEATER", "COMPARATOR", "DAYLIGHT_DETECTOR",
                 "BELL", "RESPAWN_ANCHOR", "NOTE_BLOCK", "TARGET" ->
                ChunkManager.FLAG_INTERACT_REDSTONE;
            default -> {
                if (typeName.endsWith("_SHULKER_BOX") || typeName.endsWith("_CAKE") || typeName.startsWith("POTTED_")) {
                    yield ChunkManager.FLAG_INTERACT_CHEST;
                }
                if (typeName.endsWith("_DOOR") || typeName.endsWith("_TRAPDOOR") || typeName.endsWith("_FENCE_GATE")) {
                    yield ChunkManager.FLAG_INTERACT_DOOR;
                }
                if (typeName.endsWith("_BUTTON")) {
                    yield ChunkManager.FLAG_INTERACT_REDSTONE;
                }
                yield null;
            }
        };
    }

    // ── Entity protection ──

    /**
     * Prevents players from attacking/destroying entities (minecarts, animals, armor stands, etc.)
     * in chunks claimed by someone else when mob-protection flag is enabled.
     * Hostile monsters (zombies, creepers, skeletons, etc.) are explicitly excluded so players
     * can defend friends from hostile threats.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (event.getEntity() instanceof Player) return; // Handled in onPvP
        if (isHostileMob(event.getEntity())) return; // Allow defending players from monsters

        Player player = resolveAttacker(event.getDamager());
        Chunk chunk = event.getEntity().getLocation().getChunk();
        if (player == null) {
            if (event.getEntity() instanceof ArmorStand && chunkManager.isChunkClaimed(chunk)) {
                event.setCancelled(true);
            }
            return;
        }

        if (canModifyChunk(player, chunk)) return;

        if (event.getEntity() instanceof ArmorStand) {
            event.setCancelled(true);
            if (messages.isMessageEnabled("deny-break")) {
                player.sendMessage(messages.getFor(player.getUniqueId(), "deny-break"));
            }
            return;
        }

        if (chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_MOB_PROTECTION)) {
            event.setCancelled(true);
            if (messages.isMessageEnabled("deny-entity")) {
                player.sendMessage(messages.getFor(player.getUniqueId(), "deny-entity"));
            }
        }
    }

    private boolean isHostileMob(Entity entity) {
        if (entity instanceof org.bukkit.entity.Monster) return true;
        if (entity instanceof org.bukkit.entity.Slime) return true;
        if (entity instanceof org.bukkit.entity.Ghast) return true;
        if (entity instanceof org.bukkit.entity.Phantom) return true;
        if (entity instanceof org.bukkit.entity.Shulker) return true;
        if (entity instanceof org.bukkit.entity.Hoglin) return true;
        if (entity instanceof org.bukkit.entity.Boss) return true;

        // Check if neutral mob is currently aggressive/angry
        if (entity instanceof org.bukkit.entity.Bee bee && bee.getAnger() > 0) return true;
        if (entity instanceof org.bukkit.entity.PigZombie pz && pz.isAngry()) return true;
        if (entity instanceof org.bukkit.entity.Wolf wolf && wolf.isAngry()) return true;
        if (entity instanceof org.bukkit.entity.IronGolem golem && golem.getTarget() instanceof Player) return true;

        try {
            if (entity instanceof org.bukkit.entity.Enemy) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    // ── Fire spread protection (flag-gated) ──

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBurn(org.bukkit.event.block.BlockBurnEvent event) {
        Chunk chunk = event.getBlock().getChunk();
        if (chunkManager.isChunkClaimed(chunk) && chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_FIRE_SPREAD)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockIgnite(org.bukkit.event.block.BlockIgniteEvent event) {
        Chunk chunk = event.getBlock().getChunk();
        if (!chunkManager.isChunkClaimed(chunk)) {
            return;
        }

        // Player-driven ignition (flint & steel, fire charge, etc.) requires build trust regardless of fire-spread flag
        if (event.getPlayer() != null) {
            checkModifyOrCancel(event.getPlayer(), chunk, event, "deny-place");
            return;
        }

        if (event.getIgnitingEntity() != null) {
            Player attacker = resolveAttacker(event.getIgnitingEntity());
            if (attacker != null) {
                checkModifyOrCancel(attacker, chunk, event, "deny-place");
                return;
            }
        }

        org.bukkit.event.block.BlockIgniteEvent.IgniteCause cause = event.getCause();
        if (cause == org.bukkit.event.block.BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL
                || cause == org.bukkit.event.block.BlockIgniteEvent.IgniteCause.FIREBALL) {
            // Block dispenser/fireball ignition originating from outside the claim
            org.bukkit.block.Block ignitingBlock = event.getIgnitingBlock();
            UUID targetOwner = chunkManager.getChunkOwner(chunk);
            UUID sourceOwner = ignitingBlock != null ? chunkManager.getChunkOwner(ignitingBlock.getChunk()) : null;
            if (!targetOwner.equals(sourceOwner)) {
                event.setCancelled(true);
                return;
            }
        }

        if (chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_FIRE_SPREAD)
                && (cause == org.bukkit.event.block.BlockIgniteEvent.IgniteCause.SPREAD
                        || cause == org.bukkit.event.block.BlockIgniteEvent.IgniteCause.LAVA
                        || cause == org.bukkit.event.block.BlockIgniteEvent.IgniteCause.LIGHTNING)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockSpread(org.bukkit.event.block.BlockSpreadEvent event) {
        Chunk chunk = event.getBlock().getChunk();
        if (chunkManager.isChunkClaimed(chunk) && chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_FIRE_SPREAD)) {
            String type = event.getSource().getType().name();
            if (type.contains("FIRE")) {
                event.setCancelled(true);
            }
        }
    }

    /**
     * Prevents players from destroying vehicles (minecarts, boats) in claimed chunks.
     * This covers cases EntityDamageByEntityEvent may miss (e.g., empty minecart punch-destroy).
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onVehicleDestroy(VehicleDestroyEvent event) {
        if (!(event.getAttacker() instanceof Player player)) return;

        Chunk chunk = event.getVehicle().getLocation().getChunk();
        checkModifyOrCancel(player, chunk, event, "deny-entity");
    }

    /**
     * Prevents untrusted visitors from pulling claimed animals, villagers, armor stands, or vehicles
     * across boundaries using fishing rods, and protects players in PvP-disabled claims.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerFish(org.bukkit.event.player.PlayerFishEvent event) {
        Entity caught = event.getCaught();
        if (caught == null) return;

        Chunk targetChunk = caught.getLocation().getChunk();
        if (caught instanceof Player victim) {
            if (!victim.equals(event.getPlayer()) && chunkManager.isChunkFlagEnabled(targetChunk, ChunkManager.FLAG_PVP)) {
                event.setCancelled(true);
                event.getHook().remove();
                if (messages.isMessageEnabled("deny-pvp")) {
                    event.getPlayer().sendMessage(messages.getFor(event.getPlayer().getUniqueId(), "deny-pvp"));
                }
            }
            return;
        }

        if (isHostileMob(caught)) return;
        if (caught instanceof org.bukkit.entity.Item) return;

        if (!checkModifyOrCancel(event.getPlayer(), targetChunk, event, "deny-entity")) {
            event.getHook().remove();
        }
    }

    /**
     * Prevents untrusted visitors from attaching leads to entities or hitch posts inside claims.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerLeashEntity(org.bukkit.event.entity.PlayerLeashEntityEvent event) {
        Player player = event.getPlayer();
        Chunk entityChunk = event.getEntity().getLocation().getChunk();
        Chunk holderChunk = event.getLeashHolder().getLocation().getChunk();
        if (!canModifyChunk(player, entityChunk) || !canModifyChunk(player, holderChunk)) {
            event.setCancelled(true);
            if (messages.isMessageEnabled("deny-interact")) {
                player.sendMessage(messages.getFor(player.getUniqueId(), "deny-interact"));
            }
        }
    }

    /**
     * Prevents untrusted visitors from unleashing entities inside claims.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerUnleashEntity(org.bukkit.event.player.PlayerUnleashEntityEvent event) {
        Chunk chunk = event.getEntity().getLocation().getChunk();
        checkModifyOrCancel(event.getPlayer(), chunk, event, "deny-interact");
    }

    /**
     * Prevents untrusted visitors with Bad Omen from triggering village raids inside claimed chunks.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onRaidTrigger(org.bukkit.event.raid.RaidTriggerEvent event) {
        Player player = event.getPlayer();
        Chunk raidChunk = event.getRaid().getLocation().getChunk();
        Chunk playerChunk = player.getLocation().getChunk();
        if ((chunkManager.isChunkClaimed(raidChunk) && !canModifyChunk(player, raidChunk))
                || (chunkManager.isChunkClaimed(playerChunk) && !canModifyChunk(player, playerChunk))) {
            event.setCancelled(true);
            if (messages.isMessageEnabled("deny-interact")) {
                player.sendMessage(messages.getFor(player.getUniqueId(), "deny-interact"));
            }
        }
    }

    /**
     * Prevents untrusted visitors from warping inside claims using Chorus Fruit or Ender Pearls.
     * Teleporting out into wilderness remains permitted.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerTeleport(org.bukkit.event.player.PlayerTeleportEvent event) {
        if (event.getTo() == null) return;
        org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause = event.getCause();
        if (cause != org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT
                && cause != org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.ENDER_PEARL) {
            return;
        }
        Chunk toChunk = event.getTo().getChunk();
        if (chunkManager.isChunkClaimed(toChunk)) {
            checkModifyOrCancel(event.getPlayer(), toChunk, event, "deny-interact");
        }
    }

    /**
     * Prevents untrusted visitors from entering vehicles (boats, minecarts, horses, pigs) in claimed chunks.
     * Uses standard Bukkit VehicleEnterEvent which exists across all Spigot/Paper versions.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onVehicleEnter(org.bukkit.event.vehicle.VehicleEnterEvent event) {
        if (!(event.getEntered() instanceof Player player)) return;
        Chunk chunk = event.getVehicle().getLocation().getChunk();
        checkModifyOrCancel(player, chunk, event, "deny-interact");
    }

    /**
     * Dynamically binds EntityMountEvent without a hard compile-time reference to
     * org.spigotmc.event.entity.EntityMountEvent (moved to org.bukkit.event.entity in 1.20.4+
     * and removed from org.spigotmc in newer Paper/Spigot builds).
     */
    @SuppressWarnings("unchecked")
    public void registerDynamicMountListener() {
        Class<? extends org.bukkit.event.Event> mountEventClass = null;
        for (String className : new String[]{
                "org.bukkit.event.entity.EntityMountEvent",
                "org.spigotmc.event.entity.EntityMountEvent"
        }) {
            try {
                Class<?> candidate = Class.forName(className);
                if (org.bukkit.event.Event.class.isAssignableFrom(candidate)) {
                    mountEventClass = (Class<? extends org.bukkit.event.Event>) candidate;
                    break;
                }
            } catch (ClassNotFoundException ignored) {
            }
        }
        if (mountEventClass == null) {
            return;
        }

        final Class<? extends org.bukkit.event.Event> resolvedClass = mountEventClass;
        final java.lang.reflect.Method getEntityMethod;
        final java.lang.reflect.Method getMountMethod;
        try {
            getEntityMethod = resolvedClass.getMethod("getEntity");
            getMountMethod = resolvedClass.getMethod("getMount");
        } catch (NoSuchMethodException e) {
            plugin.getLogger().warning("Could not bind EntityMountEvent methods: " + e.getMessage());
            return;
        }

        org.bukkit.plugin.EventExecutor executor = (listener, event) -> {
            if (!resolvedClass.isInstance(event) || !(event instanceof Cancellable cancellable)) return;
            try {
                Object entityObj = getEntityMethod.invoke(event);
                Object mountObj = getMountMethod.invoke(event);
                if (!(entityObj instanceof Player player) || !(mountObj instanceof Entity mount)) return;
                if (mount instanceof Player) return;
                Chunk chunk = mount.getLocation().getChunk();
                checkModifyOrCancel(player, chunk, cancellable, "deny-interact");
            } catch (ReflectiveOperationException ignored) {
            }
        };

        plugin.getServer().getPluginManager().registerEvent(
                resolvedClass, this, EventPriority.HIGH, executor, plugin, true);
    }

    /**
     * Prevents players from interacting with entities (right-click on villagers, minecart chests,
     * storage minecarts, etc.) in claimed chunks.
     * Hostile monsters and angry mobs are explicitly permitted for custom weapons and defense.
     * Villager and Wandering Trader trading is governed by the interact-villagers claim flag.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerInteractEntity(PlayerInteractEntityEvent event) {
        // Don't block interaction with other players
        if (event.getRightClicked() instanceof Player) return;

        // Allow interacting with hostile monsters (e.g. name tags, custom right-click combat systems)
        if (isHostileMob(event.getRightClicked())) return;

        Chunk chunk = event.getRightClicked().getLocation().getChunk();
        if (canModifyChunk(event.getPlayer(), chunk)) return;

        Entity clicked = event.getRightClicked();

        // Villager and Wandering Trader trading protection
        if (clicked instanceof org.bukkit.entity.AbstractVillager) {
            if (chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_INTERACT_VILLAGERS)) {
                event.setCancelled(true);
                if (messages.isMessageEnabled("deny-interact")) {
                    String msg = messages.getFor(event.getPlayer().getUniqueId(), "deny-villager-trade");
                    if (msg == null || msg.isEmpty() || msg.startsWith("Unknown message")) {
                        msg = messages.getFor(event.getPlayer().getUniqueId(), "deny-interact");
                    }
                    event.getPlayer().sendMessage(msg);
                }
            }
            return;
        }

        // Other entities (storage minecarts, boats, animals, etc.)
        event.setCancelled(true);
        if (messages.isMessageEnabled("deny-interact")) {
            event.getPlayer().sendMessage(messages.getFor(event.getPlayer().getUniqueId(), "deny-interact"));
        }
    }

    /**
     * Prevents players from taking/placing items in armor stands in claimed chunks.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        Chunk chunk = event.getRightClicked().getLocation().getChunk();
        if (canModifyChunk(event.getPlayer(), chunk)) return;

        event.setCancelled(true);
        if (messages.isMessageEnabled("deny-interact")) {
            event.getPlayer().sendMessage(messages.getFor(event.getPlayer().getUniqueId(), "deny-interact"));
        }
    }

    /**
     * Prevents explosions and non-player entities (mobs, projectiles) from popping hanging entities
     * (item frames, glow item frames, paintings, leash hitches) off walls inside claimed chunks.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingBreakGeneral(org.bukkit.event.hanging.HangingBreakEvent event) {
        if (event.getCause() != org.bukkit.event.hanging.HangingBreakEvent.RemoveCause.EXPLOSION) {
            return;
        }
        Chunk chunk = event.getEntity().getLocation().getChunk();
        if (chunkManager.isChunkClaimed(chunk)
                && (chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_EXPLOSIONS)
                || chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_MOB_GRIEFING))) {
            event.setCancelled(true);
        }
    }

    /**
     * Prevents players and non-trusted entities/projectiles from breaking hanging entities (item frames, paintings) in claimed chunks.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakByEntityEvent event) {
        Chunk chunk = event.getEntity().getLocation().getChunk();
        Player player = resolveAttacker(event.getRemover());
        if (player == null) {
            if (chunkManager.isChunkClaimed(chunk)
                    && (chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_EXPLOSIONS)
                    || chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_MOB_GRIEFING)
                    || chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_MOB_PROTECTION))) {
                event.setCancelled(true);
            }
            return;
        }

        if (canModifyChunk(player, chunk)) return;

        event.setCancelled(true);
        if (messages.isMessageEnabled("deny-break")) {
            player.sendMessage(messages.getFor(player.getUniqueId(), "deny-break"));
        }
    }

    /**
     * Prevents players from placing hanging entities (item frames, paintings) in claimed chunks.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingPlace(HangingPlaceEvent event) {
        if (event.getPlayer() == null) return;

        Chunk chunk = event.getEntity().getLocation().getChunk();
        if (canModifyChunk(event.getPlayer(), chunk)) return;

        event.setCancelled(true);
        if (messages.isMessageEnabled("deny-place")) {
            event.getPlayer().sendMessage(messages.getFor(event.getPlayer().getUniqueId(), "deny-place"));
        }
    }

    // ── Mob griefing protection (flag-gated) ──

    /**
     * Prevents non-player entities (mobs, horses, ravagers, etc.) from trampling
     * farmland crops and turtle/sniffer eggs inside claimed chunks.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityInteract(org.bukkit.event.entity.EntityInteractEvent event) {
        String typeName = event.getBlock().getType().name();
        if (!typeName.equals("FARMLAND") && !typeName.equals("TURTLE_EGG") && !typeName.equals("SNIFFER_EGG")) {
            return;
        }
        if (chunkManager.isChunkClaimed(event.getBlock().getChunk())) {
            event.setCancelled(true);
        }
    }

    /**
     * Prevents mobs from forming blocks when mob-griefing is enabled, and blocks untrusted
     * players from forming blocks (e.g. Frost Walker frosted ice) inside claims.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityBlockForm(EntityBlockFormEvent event) {
        Chunk chunk = event.getBlock().getChunk();
        if (event.getEntity() instanceof Player player) {
            if (!canModifyChunk(player, chunk)) {
                event.setCancelled(true);
            }
            return;
        }
        // Only block non-player entities if chunk is claimed AND flag is enabled
        if (chunkManager.isChunkClaimed(chunk) && chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_MOB_GRIEFING)) {
            event.setCancelled(true);
        }
    }

    /**
     * Prevents mobs from changing blocks in claimed chunks when mob-griefing flag is enabled.
     * Covers: enderman pickup/place, silverfish, ravager, zombie door breaking, wither skulls,
     * as well as untrusted players (e.g. burning player melting powder snow) and player-shot projectiles.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        Chunk chunk = event.getBlock().getChunk();
        if (event.getEntity() instanceof Player player) {
            if (!canModifyChunk(player, chunk)) {
                event.setCancelled(true);
            }
            return;
        }
        if (event.getEntity() instanceof org.bukkit.entity.Projectile proj
                && proj.getShooter() instanceof Player shooter) {
            if (!canModifyChunk(shooter, chunk)) {
                event.setCancelled(true);
            }
            return;
        }
        // Only block non-player entities if chunk is claimed AND flag is enabled
        if (chunkManager.isChunkClaimed(chunk) && chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_MOB_GRIEFING)) {
            event.setCancelled(true);
        }
    }

    /**
     * Prevents untrusted players from using projectiles (arrows, tridents, snowballs, wind charges)
     * to trigger or break sensitive blocks (TNT, bells, target blocks, chorus flowers, pots, candles, buttons).
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onProjectileHit(org.bukkit.event.entity.ProjectileHitEvent event) {
        org.bukkit.block.Block hitBlock = event.getHitBlock();
        if (hitBlock == null) return;
        if (!(event.getEntity().getShooter() instanceof Player shooter)) return;

        Chunk chunk = hitBlock.getChunk();
        if (!chunkManager.isChunkClaimed(chunk) || canModifyChunk(shooter, chunk)) return;

        String name = hitBlock.getType().name();
        boolean isSensitive = name.equals("TNT")
                || name.equals("BELL")
                || name.equals("TARGET")
                || name.equals("CHORUS_FLOWER")
                || name.equals("DECORATED_POT")
                || name.equals("CAMPFIRE")
                || name.equals("SOUL_CAMPFIRE")
                || name.equals("CANDLE")
                || name.endsWith("_CANDLE")
                || name.endsWith("_BUTTON");
        if (isSensitive) {
            event.setCancelled(true);
        }
    }

    /**
     * Prevents untrusted players, cross-border redstone, fire, or explosions from priming TNT in claims.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTNTPrime(org.bukkit.event.block.TNTPrimeEvent event) {
        Chunk chunk = event.getBlock().getChunk();
        if (!chunkManager.isChunkClaimed(chunk)) return;

        Entity primingEntity = event.getPrimingEntity();
        if (primingEntity != null) {
            Player attacker = resolveAttacker(primingEntity);
            if (attacker != null) {
                checkModifyOrCancel(attacker, chunk, event, "deny-interact");
                return;
            }
        }

        org.bukkit.block.Block primingBlock = event.getPrimingBlock();
        if (primingBlock != null) {
            UUID targetOwner = chunkManager.getChunkOwner(chunk);
            UUID sourceOwner = chunkManager.getChunkOwner(primingBlock.getChunk());
            if (targetOwner != null && !targetOwner.equals(sourceOwner)) {
                event.setCancelled(true);
                return;
            }
        }

        org.bukkit.event.block.TNTPrimeEvent.PrimeCause cause = event.getCause();
        if ((cause == org.bukkit.event.block.TNTPrimeEvent.PrimeCause.EXPLOSION
                && chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_EXPLOSIONS))
                || (cause == org.bukkit.event.block.TNTPrimeEvent.PrimeCause.FIRE
                && chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_FIRE_SPREAD))) {
            event.setCancelled(true);
        }
    }

    /**
     * Prevents trees or giant mushrooms grown outside or on the border of a claim from
     * replacing blocks inside claimed chunks owned by other players.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onStructureGrow(StructureGrowEvent event) {
        UUID originOwner = chunkManager.getChunkOwner(event.getLocation().getChunk());
        Player player = event.getPlayer();

        event.getBlocks().removeIf(state -> {
            Chunk targetChunk = state.getLocation().getChunk();
            UUID targetOwner = chunkManager.getChunkOwner(targetChunk);
            if (targetOwner == null) {
                return originOwner != null && chunkManager.isWildernessProtected(targetChunk.getWorld(), "block-outward-spread");
            }
            if (player != null) {
                return !canModifyChunk(player, targetChunk);
            }
            return !targetOwner.equals(originOwner);
        });
    }

    /**
     * Prevents cross-dimension Nether portal creation from replacing blocks inside claims
     * unless created by an owner or trusted player.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPortalCreate(PortalCreateEvent event) {
        Player player = event.getEntity() instanceof Player p ? p : null;
        for (org.bukkit.block.BlockState state : event.getBlocks()) {
            Chunk targetChunk = state.getLocation().getChunk();
            if (!chunkManager.isChunkClaimed(targetChunk)) {
                continue;
            }
            if (player == null || !canModifyChunk(player, targetChunk)) {
                event.setCancelled(true);
                return;
            }
        }
    }

    /**
     * Removes claimed-chunk blocks from entity explosion damage lists when explosions flag
     * (or mob-griefing flag for living/monster explosions) is enabled.
     * Covers: creepers, wither, ghast fireballs, TNT, etc.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        Entity exploder = event.getEntity();
        boolean isMobExplosion = exploder instanceof LivingEntity
                || exploder instanceof org.bukkit.entity.Fireball
                || exploder instanceof org.bukkit.entity.WitherSkull;
        event.blockList().removeIf(block -> {
            Chunk c = block.getChunk();
            if (!chunkManager.isChunkClaimed(c)) {
                return chunkManager.isWildernessProtected(c.getWorld(), "block-explosions");
            }
            return chunkManager.isChunkFlagEnabled(c, ChunkManager.FLAG_EXPLOSIONS)
                    || (isMobExplosion && chunkManager.isChunkFlagEnabled(c, ChunkManager.FLAG_MOB_GRIEFING));
        });
    }

    /**
     * Removes claimed-chunk blocks from block explosion damage lists when explosions flag is enabled.
     * Covers: TNT, respawn anchors, beds in nether, etc.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(block -> {
            Chunk c = block.getChunk();
            if (!chunkManager.isChunkClaimed(c)) {
                return chunkManager.isWildernessProtected(c.getWorld(), "block-explosions");
            }
            return chunkManager.isChunkFlagEnabled(c, ChunkManager.FLAG_EXPLOSIONS);
        });
    }

    // ── Mob spawning prevention (flag-gated) ──

    /**
     * Prevents creature spawning in claimed chunks when mob-spawning flag is enabled.
     * Only blocks natural/spawner/chunk-gen spawns; spawn eggs and breeding still work.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCreatureSpawn(CreatureSpawnEvent event) {
        if (event.getEntity() instanceof Player) return;
        CreatureSpawnEvent.SpawnReason reason = event.getSpawnReason();
        if (reason == CreatureSpawnEvent.SpawnReason.NATURAL
                || reason == CreatureSpawnEvent.SpawnReason.SPAWNER
                || reason == CreatureSpawnEvent.SpawnReason.CHUNK_GEN
                || reason == CreatureSpawnEvent.SpawnReason.DEFAULT
                || reason == CreatureSpawnEvent.SpawnReason.JOCKEY
                || reason == CreatureSpawnEvent.SpawnReason.PATROL
                || reason == CreatureSpawnEvent.SpawnReason.RAID
                || reason == CreatureSpawnEvent.SpawnReason.REINFORCEMENTS) {
            Chunk chunk = event.getEntity().getLocation().getChunk();
            // Only block if chunk is claimed AND flag is enabled
            if (chunkManager.isChunkClaimed(chunk) && chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_MOB_SPAWNING)) {
                event.setCancelled(true);
            }
        }
    }

    // ── Mob entry prevention (periodic task, flag-gated) ──

    private static final java.lang.reflect.Method CHUNK_IS_ENTITIES_LOADED;
    static {
        java.lang.reflect.Method m = null;
        try {
            m = Chunk.class.getMethod("isEntitiesLoaded");
        } catch (NoSuchMethodException ignored) {
        }
        CHUNK_IS_ENTITIES_LOADED = m;
    }

    private boolean isChunkEntitiesLoaded(Chunk chunk) {
        if (CHUNK_IS_ENTITIES_LOADED == null) return true;
        try {
            return Boolean.TRUE.equals(CHUNK_IS_ENTITIES_LOADED.invoke(chunk));
        } catch (ReflectiveOperationException ignored) {
            return true;
        }
    }

    /**
     * Starts a periodic task that pushes non-protected mobs out of loaded claimed chunks
     * that have the mob-entry flag enabled, avoiding global world.getLivingEntities() scans.
     */
    private void startMobEntryTask() {
        new BukkitRunnable() {
            @Override
            public void run() {
                if (!chunkManager.hasAnyMobEntryFlagEnabled()) {
                    return;
                }
                for (java.util.Map.Entry<String, UUID> entry : chunkManager.getClaimedChunksView().entrySet()) {
                    String key = entry.getKey();
                    UUID owner = entry.getValue();
                    String claimName = chunkManager.getChunkClaimName(key);
                    if (!chunkManager.getClaimFlag(owner, claimName != null ? claimName : "world", ChunkManager.FLAG_MOB_ENTRY)) {
                        continue;
                    }

                    int lastColon = key.lastIndexOf(':');
                    int secondLastColon = lastColon > 0 ? key.lastIndexOf(':', lastColon - 1) : -1;
                    if (secondLastColon <= 0) continue;

                    String worldName = key.substring(0, secondLastColon);
                    World world = plugin.getServer().getWorld(worldName);
                    if (world == null) continue;

                    int cx, cz;
                    try {
                        cx = Integer.parseInt(key.substring(secondLastColon + 1, lastColon));
                        cz = Integer.parseInt(key.substring(lastColon + 1));
                    } catch (NumberFormatException e) {
                        continue;
                    }

                    if (!world.isChunkLoaded(cx, cz)) continue;

                    Chunk chunk = world.getChunkAt(cx, cz);
                    if (!isChunkEntitiesLoaded(chunk)) continue;
                    for (Entity entity : chunk.getEntities()) {
                        if (!(entity instanceof LivingEntity living)) continue;
                        if (living instanceof Player || living instanceof ArmorStand) continue;
                        if (isProtectedFromMobEntry(living)) continue;
                        pushOutOfChunk(living, chunk);
                    }
                }
            }
        }.runTaskTimer(plugin, 10L, 10L); // every 0.5 seconds
    }

    private boolean isProtectedFromMobEntry(LivingEntity entity) {
        if (entity instanceof org.bukkit.entity.Tameable tame && tame.isTamed()) return true;
        if (entity.getCustomName() != null) return true;
        return entity instanceof org.bukkit.entity.IronGolem
                || entity instanceof org.bukkit.entity.AbstractVillager;
    }

    /**
     * Teleports an entity to just outside the nearest edge of the given chunk.
     * If the destination chunk also has mob-entry protection, removes non-protected mobs
     * while preserving tamed pets, custom-named entities, iron golems, and villagers.
     */
    private void pushOutOfChunk(LivingEntity entity, Chunk chunk) {
        if (isProtectedFromMobEntry(entity)) {
            return;
        }
        Location loc = entity.getLocation();
        double x = loc.getX();
        double z = loc.getZ();

        // Chunk boundaries in world coordinates
        double minX = chunk.getX() * 16.0;
        double maxX = minX + 16.0;
        double minZ = chunk.getZ() * 16.0;
        double maxZ = minZ + 16.0;

        // Distance to each edge
        double dMinX = x - minX;
        double dMaxX = maxX - x;
        double dMinZ = z - minZ;
        double dMaxZ = maxZ - z;

        double nearest = Math.min(Math.min(dMinX, dMaxX), Math.min(dMinZ, dMaxZ));

        double newX = x;
        double newZ = z;

        if (nearest == dMinX) {
            newX = minX - 0.5;
        } else if (nearest == dMaxX) {
            newX = maxX + 0.5;
        } else if (nearest == dMinZ) {
            newZ = minZ - 0.5;
        } else {
            newZ = maxZ + 0.5;
        }

        World world = loc.getWorld();
        if (world == null) return;
        int destChunkX = ((int) Math.floor(newX)) >> 4;
        int destChunkZ = ((int) Math.floor(newZ)) >> 4;
        if (!world.isChunkLoaded(destChunkX, destChunkZ)) {
            return;
        }

        double safeY = findSafePushY(world, (int) Math.floor(newX), loc.getBlockY(), (int) Math.floor(newZ));
        Location dest = new Location(world, newX, safeY, newZ, loc.getYaw(), loc.getPitch());

        // If the destination chunk is also protected, only remove non-protected mobs
        if (chunkManager.isChunkFlagEnabled(dest.getChunk(), ChunkManager.FLAG_MOB_ENTRY)) {
            if (!isProtectedFromMobEntry(entity)) {
                entity.remove();
            }
            return;
        }

        entity.teleport(dest);
    }

    private double findSafePushY(World world, int x, int baseY, int z) {
        int minY = world.getMinHeight() + 1;
        int maxY = world.getMaxHeight() - 2;
        int clampedBase = Math.max(minY, Math.min(maxY, baseY));
        // Try baseY, then slightly above, then slightly below so mobs don't suffocate inside walls
        int[] offsets = {0, 1, 2, 3, -1, -2};
        for (int off : offsets) {
            int y = clampedBase + off;
            if (y < minY || y > maxY) continue;
            if (!world.getBlockAt(x, y, z).getType().isSolid()
                    && !world.getBlockAt(x, y + 1, z).getType().isSolid()
                    && world.getBlockAt(x, y - 1, z).getType().isSolid()) {
                return y;
            }
        }
        for (int off : offsets) {
            int y = clampedBase + off;
            if (y < minY || y > maxY) continue;
            if (!world.getBlockAt(x, y, z).getType().isSolid()
                    && !world.getBlockAt(x, y + 1, z).getType().isSolid()) {
                return y;
            }
        }
        return baseY;
    }

    // ── PvP prevention (flag-gated) ──

    /**
     * Prevents player-vs-player combat in claimed chunks when pvp flag is enabled.
     * Checked on the victim's chunk.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPvP(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) return;
        Player attacker = resolveAttacker(event.getDamager());
        if (attacker == null) return;
        if (attacker.equals(victim)) return; // self-damage is fine

        Chunk chunk = victim.getLocation().getChunk();
        if (chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_PVP)) {
            event.setCancelled(true);
            if (messages.isMessageEnabled("deny-pvp")) {
                attacker.sendMessage(messages.getFor(attacker.getUniqueId(), "deny-pvp"));
            }
        }
    }

    /**
     * Prevents player-thrown harmful splash potions from bypassing PvP or mob protection flags inside claims.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPotionSplash(org.bukkit.event.entity.PotionSplashEvent event) {
        if (!(event.getEntity().getShooter() instanceof Player shooter)) return;
        boolean hasHarmful = false;
        for (org.bukkit.potion.PotionEffect effect : event.getEntity().getEffects()) {
            if (isHarmfulPotionEffect(effect.getType())) {
                hasHarmful = true;
                break;
            }
        }
        if (!hasHarmful) return;

        for (LivingEntity affected : event.getAffectedEntities()) {
            Chunk chunk = affected.getLocation().getChunk();
            if (!chunkManager.isChunkClaimed(chunk)) continue;
            if (affected instanceof Player victim) {
                if (!victim.equals(shooter) && chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_PVP)) {
                    event.setIntensity(victim, 0.0);
                }
            } else if (!isHostileMob(affected)
                    && chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_MOB_PROTECTION)
                    && !canModifyChunk(shooter, chunk)) {
                event.setIntensity(affected, 0.0);
            }
        }
    }

    /**
     * Prevents player-thrown harmful lingering potions from spawning clouds inside protected claims.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLingeringPotionSplash(org.bukkit.event.entity.LingeringPotionSplashEvent event) {
        if (!(event.getEntity().getShooter() instanceof Player shooter)) return;
        boolean hasHarmful = false;
        for (org.bukkit.potion.PotionEffect effect : event.getEntity().getEffects()) {
            if (isHarmfulPotionEffect(effect.getType())) {
                hasHarmful = true;
                break;
            }
        }
        if (!hasHarmful) return;

        Chunk chunk = event.getAreaEffectCloud().getLocation().getChunk();
        if (!chunkManager.isChunkClaimed(chunk)) return;
        if (chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_PVP)
                || (chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_MOB_PROTECTION)
                && !canModifyChunk(shooter, chunk))) {
            if (!canModifyChunk(shooter, chunk) || chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_PVP)) {
                event.setCancelled(true);
            }
        }
    }

    private boolean isHarmfulPotionEffect(org.bukkit.potion.PotionEffectType type) {
        if (type == null) return false;
        return switch (type.getName().toUpperCase()) {
            case "HARM", "INSTANT_DAMAGE", "POISON", "WITHER", "WEAKNESS",
                 "SLOW", "SLOWNESS", "BLINDNESS", "HUNGER", "LEVITATION",
                 "DARKNESS", "UNLUCK", "SLOW_DIGGING", "MINING_FATIGUE",
                 "CONFUSION", "NAUSEA", "INFESTED", "OOZING", "WEAVING", "WIND_CHARGED" -> true;
            default -> false;
        };
    }

    /**
     * Blocks indirect explosion damage from End Crystals, Respawn Anchors, Beds, TNT,
     * TNT Minecarts, Creepers, Withers, and Fireballs to players (when PvP protection is active)
     * and non-hostile entities / armor stands (when mob-protection, explosions, or mob-griefing is active).
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onIndirectExplosionDamage(EntityDamageEvent event) {
        EntityDamageEvent.DamageCause cause = event.getCause();
        boolean isExplosion = cause == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION
                || cause == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION;
        boolean isCrystalOrTnt = event instanceof EntityDamageByEntityEvent ebe
                && (ebe.getDamager() instanceof EnderCrystal
                || ebe.getDamager() instanceof org.bukkit.entity.TNTPrimed
                || ebe.getDamager() instanceof org.bukkit.entity.minecart.ExplosiveMinecart);
        if (!isExplosion && !isCrystalOrTnt) {
            return;
        }

        Entity victim = event.getEntity();
        Chunk chunk = victim.getLocation().getChunk();
        if (!chunkManager.isChunkClaimed(chunk)) {
            return;
        }

        if (victim instanceof Player) {
            if (chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_PVP)) {
                event.setCancelled(true);
            }
        } else if (victim instanceof ArmorStand) {
            if (chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_EXPLOSIONS)
                    || chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_MOB_GRIEFING)
                    || chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_MOB_PROTECTION)) {
                event.setCancelled(true);
            }
        } else if (!isHostileMob(victim)) {
            if (chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_MOB_PROTECTION)
                    || chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_EXPLOSIONS)
                    || chunkManager.isChunkFlagEnabled(chunk, ChunkManager.FLAG_MOB_GRIEFING)) {
                event.setCancelled(true);
            }
        }
    }

    // ── Utility ──

    /**
     * Resolves the actual player attacker from a damage source.
     * Handles direct player hits, projectiles, lingering potion clouds, and player-primed TNT.
     */
    private Player resolveAttacker(Entity damager) {
        if (damager instanceof Player p) return p;
        if (damager instanceof org.bukkit.entity.Projectile proj && proj.getShooter() instanceof Player p) return p;
        if (damager instanceof org.bukkit.entity.AreaEffectCloud cloud && cloud.getSource() instanceof Player p) return p;
        if (damager instanceof org.bukkit.entity.TNTPrimed tnt && tnt.getSource() instanceof Player p) return p;
        return null;
    }

    private boolean checkModifyOrCancel(Player player, Chunk chunk, Cancellable event, String denyKey) {
        String wildernessAction = "deny-break".equals(denyKey) ? "block-break"
                : ("deny-interact".equals(denyKey) ? "block-interact" : "block-place");
        String wildernessDenyKey = "deny-break".equals(denyKey) ? "deny-wilderness-break"
                : ("deny-interact".equals(denyKey) ? "deny-wilderness-interact" : "deny-wilderness-place");
        return checkModifyOrCancel(player, chunk, event, wildernessAction, denyKey, wildernessDenyKey);
    }

    private boolean checkModifyOrCancel(Player player, Chunk chunk, Cancellable event,
                                        String wildernessAction, String claimDenyKey, String wildernessDenyKey) {
        if (canModifyChunk(player, chunk, wildernessAction)) {
            return true;
        }
        event.setCancelled(true);
        boolean isWilderness = !chunkManager.isChunkClaimed(chunk);
        String msgKey = isWilderness ? wildernessDenyKey : claimDenyKey;
        if (claimDenyKey != null && messages.isMessageEnabled(claimDenyKey)) {
            player.sendMessage(messages.getFor(player.getUniqueId(), msgKey));
        }
        return false;
    }

    private boolean canModifyChunk(Player player, Chunk chunk) {
        return canModifyChunk(player, chunk, "block-place");
    }

    private boolean canModifyChunk(Player player, Chunk chunk, String wildernessAction) {
        UUID owner = chunkManager.getChunkOwner(chunk);

        if (player.hasPermission("chunkclaimprotection.bypass")) {
            return true;
        }

        // Unclaimed wilderness: enforce Plot Mode if enabled for this world and action
        if (owner == null) {
            if (chunkManager.isWildernessProtected(chunk.getWorld(), wildernessAction)
                    && !player.hasPermission("ccp.wilderness.build")) {
                return false;
            }
            return true;
        }

        if (owner.equals(player.getUniqueId())) {
            return true;
        }

        // Check if the player is trusted on this claim group
        String claimName = chunkManager.getChunkClaimName(chunk);
        if (claimName != null && chunkManager.isTrusted(owner, claimName, player.getUniqueId())) {
            return true;
        }

        return false;
    }
}
# Current Issues & Engineering Roadmap (Target: v0.9.0)

This document lists the **41 open bugs, security/grief bypasses, economy loopholes, Spigot/Paper compatibility issues, code quality issues, and user-requested features** identified in the v0.8.5 codebase audit, scheduled for **v0.9.0**.

---

## 1. Critical Economy, Limit & Data Integrity Bugs

### 1. GUI Claim Deletion Skips Economy Refunds & Event Commands
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/SettingsGUIListener.java` (lines 362–378)
- **Issue:** Deleting a claim group through the `/chunksettings` GUI (`DELETE_CONFIRM`) calls `chunkManager.unclaimByName(...)` and saves data, but never calculates or deposits the unclaim refund (`economyManager.getUnclaimRefundForTracked(...)`), never checks `messages.isMessageEnabled("unclaim-success")`, and never dispatches `event-commands.unclaim-success`.
- **Task:** Mirror `UnclaimChunkCommand`'s tracked-cost refund calculation, message toggle check, and console `event-commands.unclaim-success` execution inside `SettingsGUIListener`.
- **Status:** ✅ **FIXED** — Updated `SettingsGUIListener` (`DELETE_CONFIRM`) to snapshot tracked paid costs and chunk count before unclaiming, honor `message-toggles.unclaim-success`, issue tracked-cost refunds, and dispatch `event-commands.unclaim-success` (with leading `/` stripped).

### 2. GUI Ownership Transfer Bypasses Target Player's Max Claim Limit
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/SettingsGUIListener.java` (lines 389–410)
- **Issue:** Unlike `/chunksettings transfer <claim> <player>`, the GUI `TRANSFER_CONFIRM` handler calls `chunkManager.transferClaim(...)` directly without checking whether the recipient would exceed `max-claims-per-player` (and without notifying the recipient).
- **Task:** Enforce target player claim-limit validation in `SettingsGUIListener` before transferring ownership and send the recipient notification message.
- **Status:** ✅ **FIXED** — Added recipient `max-claims-per-player` limit check, `transferClaimWithResult(...)` name-collision protection, and online recipient notification to `SettingsGUIListener` (`TRANSFER_CONFIRM`).

### 3. Payment Executed Before `ChunkTransferEvent` & Name Collision Merging on Transfer/Purchase
- **Files:**
  - `src/main/java/org/ashin/chunkClaimPlugin2/commands/ClaimTradeCommand.java` (lines 252–265)
  - `src/main/java/org/ashin/chunkClaimPlugin2/managers/ChunkManager.java` (lines 260–292)
- **Issue:**
  1. `ClaimTradeCommand.handleBuy()` withdraws from the buyer and deposits to the seller **before** calling `chunkManager.transferClaim(...)`. If `ChunkTransferEvent` is cancelled by an external plugin (or `transferred == 0`), the buyer loses money and receives 0 chunks.
  2. If the buyer/recipient already owns a claim group with the same `claimName`, `transferClaim()` merges the transferred chunks into the buyer's existing group, overwrites the buyer's existing `claimFlags` with the seller's flags, removes the buyer's sale listing (`claimPrices.remove(newKey)`), and exposes the new chunks to the buyer's existing trusted players.
- **Task:** Transfer ownership (or verify non-cancelled `ChunkTransferEvent`) before finalizing/depositing payment (refunding buyer on cancellation), and prevent or disambiguate claim name collisions on transfer/purchase.
- **Status:** ✅ **FIXED** — Added `ChunkManager.transferClaimWithResult(...)` with `resolveUniqueTransferName(...)` to auto-disambiguate colliding names without merging flags/deleting recipient listings; updated `ClaimTradeCommand.handleBuy()` to verify transfer success before paying the seller (refunding buyer on cancellation); and updated `ChunkSettingsCommand.handleTransfer()`.

### 4. `NaN` and `Infinity` Price Exploit in `/claimtrade sell` & Chat Sell Prompt
- **Files:**
  - `src/main/java/org/ashin/chunkClaimPlugin2/commands/ClaimTradeCommand.java` (lines 113–119)
  - `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChatRenameListener.java` (lines 100–112)
  - `src/main/java/org/ashin/chunkClaimPlugin2/managers/ChunkManager.java` (lines 443–450)
- **Issue:** `Double.parseDouble("NaN")` returns `Double.NaN` (where `price <= 0.0` evaluates to `false`), and `"Infinity"` returns `Double.POSITIVE_INFINITY`. Neither validator checks `Double.isFinite(price)`, allowing players to list claims for `NaN` or `Infinity` and corrupt `chunkclaims.yml`.
- **Task:** Validate `Double.isFinite(price) && price > 0.0` in `ClaimTradeCommand`, `ChatRenameListener`, and `ChunkManager.setClaimPrice()`.
- **Status:** ✅ **FIXED** — Added `Double.isFinite(price)` checks in `ClaimTradeCommand.handleSell()`, `ChatRenameListener.onPlayerChat()`, `ChunkManager.setClaimPrice()`, and `ChunkManager.loadData()`.

### 5. Single-Chunk `/unclaimchunk` Leaves Orphaned Ghost Listings on `/claimtrade list`
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/managers/ChunkManager.java` (lines 189–215)
- **Issue:** Unlike `adminUnclaimChunk()`, `unclaimChunk(...)` does not check whether the removed chunk was the last remaining chunk in its claim group. Unclaiming the final chunk of a listed claim via `/unclaimchunk` (no args) leaves `claimPrices`, `trustedPlayers`, and `claimFlags` orphaned—allowing players to buy a 0-chunk ghost listing on `/claimtrade`.
- **Task:** Clean up `trustedPlayers`, `claimFlags`, and `claimPrices` in `unclaimChunk(...)` when `remaining == 0` for that `(owner, claimName)` group.
- **Status:** ✅ **FIXED** — Added `cleanupGroupIfEmpty(UUID, String)` in `ChunkManager` and called it from both `unclaimChunk` overloads so unclaiming the final chunk of a group removes orphaned `trustedPlayers`, `claimFlags`, and `claimPrices` listings.

### 6. Free-Claim Tier Reset Exploit via Selective Single-Chunk Unclaiming
- **Files:**
  - `src/main/java/org/ashin/chunkClaimPlugin2/commands/UnclaimChunkCommand.java` (lines 43–60)
  - `src/main/java/org/ashin/chunkClaimPlugin2/economy/EconomyManager.java` (lines 106–112)
- **Issue:** With `free-claims: 3`, a player can claim 3 free chunks (`paid-cost: 0.0`), claim a 4th paid chunk (`paid-cost: 10.0`), then unclaim the 3 free chunks (`$0` refund). Because their owned count drops back to `1 < 3`, they can claim 2 new free chunks while retaining `paid-cost: 10.0` on chunk #4, repeating to shift paid costs onto starter chunks.
- **Task:** Track/adjust free-chunk allocation or deduct unearned free-tier resets when calculating refunds/costs so selective unclaiming of free chunks cannot be abused for infinite cost-shifting.
- **Status:** ✅ **FIXED** — Clamped economy config bounds in `EconomyManager.reload()` (including refund 0–100%), added `ChunkManager.getPlayerPaidChunkCount(UUID)` and `EconomyManager.getClaimCost(currentOwnedChunks, ownedPaidChunks)` so unclaiming free chunks while holding paid chunks never resets the free starter tier.

---

## 2. Grief Protection & Exploit Bypasses

### 7. Cross-Border Dispenser Griefing (`BlockDispenseEvent` Missing)
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java`
- **Issue:** `BlockDispenseEvent` is not handled. Dispensers placed in the wilderness facing into a claim can dispense water/lava/powder snow buckets directly inside the claim, fire primed TNT, or place boats/minecarts/shulker boxes across the border.
- **Task:** Register `BlockDispenseEvent`, compute the target block `block.getRelative(facing)`, and cancel if the target chunk is claimed and does not share the dispenser chunk's owner.
- **Status:** ✅ **FIXED** — Registered `onBlockDispense(BlockDispenseEvent)` in `ChunkProtectionListener` blocking cross-border dispensing into claimed chunks owned by a different player.

### 8. Creeper/Wither Explosion Flag Mismatch & Hanging Entity Explosion Destruction
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java` (lines 527–539, 652–670)
- **Issue:**
  1. `config.yml` documents `mob-griefing` as preventing Creeper explosions, yet `onEntityExplode` only checks `FLAG_EXPLOSIONS` and ignores `FLAG_MOB_GRIEFING` for living/monster explosions (`Creeper`, `Wither`, `WitherSkull`, `Fireball`).
  2. `onHangingBreak` only listens to `HangingBreakByEntityEvent` for `Player` removers. Explosions (`RemoveCause.EXPLOSION`) and mob projectiles still pop Item Frames, Glow Item Frames, Paintings, and Leash Hitches off walls inside claims.
- **Task:** Check `FLAG_MOB_GRIEFING` for mob-caused explosions in `onEntityExplode`, and register `HangingBreakEvent` to protect hanging entities from explosions and non-trusted entity breaks.
- **Status:** ✅ **FIXED** — Updated `onEntityExplode` to also honor `FLAG_MOB_GRIEFING` for `LivingEntity`/`Fireball`/`WitherSkull` explosions, added `onHangingBreakGeneral(HangingBreakEvent)` for explosion breaks, and protected hanging entities from non-player removers in `onHangingBreak`.

### 9. Mob & TNT-Minecart Explosions Killing Claimed Animals, Villagers & Armor Stands
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java` (lines 246–270, 833–857)
- **Issue:** `onEntityDamageByEntity` exits early when `resolveAttacker()` is `null`, and `onIndirectExplosionDamage` only checks `BLOCK_EXPLOSION`, `EnderCrystal`, and `TNTPrimed`. Lured **Creepers** or **ExplosiveMinecarts (TNT Minecarts)** pushed into claims kill claimed animals, villagers, and `ArmorStand`s.
- **Task:** Extend `onIndirectExplosionDamage` (or `onEntityDamageByEntity`) to cover `ExplosiveMinecart` and `Creeper`/mob explosion damage to non-hostile entities and `ArmorStand`s when `mob-protection` or `explosions`/`mob-griefing` is active.
- **Status:** ✅ **FIXED** — Extended `onIndirectExplosionDamage` to cover `DamageCause.ENTITY_EXPLOSION` and `ExplosiveMinecart`, and protected `ArmorStand`s unconditionally from non-player entity hits (e.g., mob projectiles) in `onEntityDamageByEntity`.

### 10. Projectile Griefing on Blocks (`EntityChangeBlockEvent` & `ProjectileHitEvent` / `TNTPrimeEvent`)
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java` (lines 597–605)
- **Issue:**
  1. `onEntityChangeBlock` returns immediately for `Player` (allowing burning players to melt `POWDER_SNOW`), and treats player-shot `Projectile`s under `FLAG_MOB_GRIEFING` instead of `canModifyChunk(shooter, chunk)` — allowing arrows/tridents/wind charges to break Chorus Flowers, Pointed Dripstone, and Decorated Pots when `mob-griefing` is disabled.
  2. `ProjectileHitEvent` and `TNTPrimeEvent` are not registered, allowing untrusted visitors to shoot Bells, Target blocks, Buttons, or ignite TNT/Campfires with Flame bows.
- **Task:** Resolve projectile shooters in `onEntityChangeBlock` via `canModifyChunk`, protect `POWDER_SNOW` from untrusted burning players, and register `ProjectileHitEvent` / `TNTPrimeEvent`.
- **Status:** ✅ **FIXED** — Updated `onEntityChangeBlock` to check `canModifyChunk` for players and player-shot projectiles, added `onProjectileHit(ProjectileHitEvent)` for sensitive blocks (`TNT`, `BELL`, `TARGET`, `CHORUS_FLOWER`, `DECORATED_POT`, campfires, candles, buttons), and added `onTNTPrime(TNTPrimeEvent)`.

### 11. Lectern Book Theft (`PlayerTakeLecternBookEvent` Missing)
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java` (lines 216–218)
- **Issue:** `PlayerTakeLecternBookEvent` is not registered. Any visitor who can open a lectern (e.g., if `interact-stonecutter` is disabled) can click **"Take Book"** to steal the book.
- **Task:** Register `PlayerTakeLecternBookEvent` and cancel if `!canModifyChunk(event.getPlayer(), event.getLectern().getChunk())`.
- **Status:** ✅ **FIXED** — Registered `onTakeLecternBook(PlayerTakeLecternBookEvent)` in `ChunkProtectionListener` enforcing `canModifyChunk`.

### 12. Right-Click Tool & Block Modification Gaps in `onPlayerInteract`
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java` (lines 176–235)
- **Issue:** Untrusted visitors can right-click inside claims to strip logs/copper/bamboo with axes, wax copper with honeycomb, till farmland/create dirt paths with hoes/shovels, harvest `BEEHIVE`/`BEE_NEST` with shears/bottles, toggle `REDSTONE_WIRE` dot/cross state, extinguish candles/campfires, set respawn in `_BED`s, or left-click `DRAGON_EGG`s when `interact-chest` is off.
- **Task:** Block untrusted block-modifying tool interactions, bed respawn/detonation, beehive harvesting, redstone wire toggling, and `DRAGON_EGG` punching inside claimed chunks.
- **Status:** ✅ **FIXED** — Added `isUnconditionalInteractBlocked(blockName, itemName)` and `LEFT_CLICK_BLOCK` `DRAGON_EGG` protection inside `ChunkProtectionListener.onPlayerInteract` covering axes, shovels, hoes, honeycomb, shears/bottles on beehives/pumpkins, flint & steel/fire charges, dyes/ink sacs/bone meal, redstone wire, candles, and beds.

### 13. Missing `PlayerBucketEntityEvent`, `PlayerShearEntityEvent` & `PlayerInteractAtEntityEvent`
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java`
- **Issue:** Visitors can scoop claimed Axolotls, Tadpoles, and Fish into buckets (`PlayerBucketEntityEvent`), shear claimed Sheep/Mooshrooms (`PlayerShearEntityEvent`), or interact with Armor Stands/entities via `PlayerInteractAtEntityEvent` (which has a separate Bukkit `HandlerList` from `PlayerInteractEntityEvent`).
- **Task:** Register all three events and enforce `canModifyChunk(...)`.
- **Status:** ✅ **FIXED** — Registered `onPlayerBucketEntity`, `onPlayerShearEntity`, and `onPlayerInteractAtEntity` in `ChunkProtectionListener` enforcing `canModifyChunk`.

### 14. Cross-Border Sponge Water Absorption (`SpongeAbsorbEvent` Missing)
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java`
- **Issue:** Placing a dry sponge in the wilderness adjacent to a claim drains water blocks up to 7 blocks inside the protected claim.
- **Task:** Register `SpongeAbsorbEvent` and filter `event.getBlocks()` to remove blocks inside claimed chunks that do not share the sponge block's owner.
- **Status:** ✅ **FIXED** — Registered `onSpongeAbsorb(SpongeAbsorbEvent)` in `ChunkProtectionListener` stripping absorbed blocks inside claims owned by another player.

### 15. Sticky Piston + Slime Block Retraction Into Claims (`shouldCancelPiston`)
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java` (lines 121–148)
- **Issue:** `shouldCancelPiston()` only checks destination blocks (`b.getRelative(direction)`) when `isExtend == true`. During `BlockPistonRetractEvent`, sticky pistons pulling slime/honey structures can pull blocks from the wilderness across the border **into** a claimed chunk.
- **Task:** Also check `b.getRelative(direction)` (the retraction destination) when `isExtend == false`.
- **Status:** ✅ **FIXED** — Removed the `if (isExtend)` guard around destination checks in `ChunkProtectionListener.shouldCancelPiston()` so sticky-piston slime/honey retractions cannot pull blocks across borders into claims.

---

## 3. Performance, Concurrency & Resource Issues

### 16. `mob-entry` Task Copies `chunkOwners` Every 0.5s, Loads Neighbor Chunks & Suffocates Mobs
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java` (lines 704–804)
- **Issue:**
  1. `startMobEntryTask()` calls `chunkManager.getClaimedChunks()` (cloning `chunkOwners`) every 10 ticks even when zero claims have `mob-entry: true`.
  2. `pushOutOfChunk()` calls `dest.getChunk()` without checking `isChunkLoaded`, forcing synchronous chunk loads along borders.
  3. `dest` reuses the mob's current `Y` coordinate without checking for solid blocks, teleporting mobs into walls/cliffs.
- **Task:** Iterate `chunkOwners` directly (or maintain a set of `mob-entry`-enabled chunk keys), guard `dest` chunk loading, and find a safe non-solid `Y` at `(newX, newZ)`.
- **Status:** ✅ **FIXED** — Added zero-copy `ChunkManager.getClaimedChunksView()` and `hasAnyMobEntryFlagEnabled()` fast-path check, guarded destination chunk loading with `isChunkLoaded(...)` before `dest.getChunk()`, and added `findSafePushY(...)` in `ChunkProtectionListener` so pushed mobs don't suffocate in walls.

### 17. `O(N)` Full-Map Scans on Every `%ccp_claimed_chunks%` Placeholder Request
- **Files:**
  - `src/main/java/org/ashin/chunkClaimPlugin2/managers/ChunkManager.java` (lines 520–526)
  - `src/main/java/org/ashin/chunkClaimPlugin2/placeholders/ChunkClaimExpansion.java` (lines 52–54)
- **Issue:** `getPlayerChunkCount(UUID)` iterates all `chunkOwners.values()` (`O(N)` across all server claims) on every placeholder evaluation, causing unnecessary CPU load on scoreboards/tablists.
- **Task:** Maintain an atomic/concurrent `Map<UUID, Integer>` (or `AtomicInteger`) counter updated on claim, unclaim, transfer, and load for `O(1)` lookups.
- **Status:** ✅ **FIXED** — Added concurrent `playerChunkCounts`, `worldChunkCounts`, `playerWorldChunkCounts`, and `knownOwnerNames` indexes in `ChunkManager` with atomic update helpers across claim, unclaim, transfer, and load paths, making `getPlayerChunkCount`, `getWorldClaimCount`, and `getPlayerWorldChunkCount` `O(1)`.

### 18. First-Join Locale Write Causes Main-Thread Disk I/O & Locks Players to Old Default Locale
- **Files:**
  - `src/main/java/org/ashin/chunkClaimPlugin2/listeners/PlayerJoinLocaleListener.java` (lines 20–26)
  - `src/main/java/org/ashin/chunkClaimPlugin2/managers/MessageManager.java` (lines 135–147)
- **Issue:** Writing `serverDefaultLocale` into `playerdata.yml` on first join triggers synchronous disk I/O on join and permanently pins players to the old default locale even if the server admin later changes `locale:` in `config.yml`.
- **Task:** Stop writing `serverDefaultLocale` to `playerdata.yml` on join; only persist when a player explicitly selects a language via `/chunklang` or the GUI (`getPlayerLocale()` already falls back to `serverDefaultLocale`).
- **Status:** ✅ **FIXED** — Removed synchronous first-join `setPlayerLocale(...)` disk write in `PlayerJoinLocaleListener` so players automatically follow server default locale updates until they explicitly pick a language.

### 19. Per-Particle Config & Enum Resolution Inside `VisualizeChunkCommand` Loop
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/commands/VisualizeChunkCommand.java` (lines 29, 184–227)
- **Issue:** `spawnParticle()` resolves `messages.getPlayerParticle()`, `ConfigMigrator.getNonBlankString()`, and `AdminSettingsGUI.resolveParticle()` on every single particle step (hundreds of times per tick), and `activeVisualizations` uses a plain `HashMap` without cleanup on disable.
- **Task:** Resolve the player's `Particle` once per visualization tick before iterating coordinates, and switch `activeVisualizations` to `ConcurrentHashMap`.
- **Status:** ✅ **FIXED** — Resolved `Particle` and `DustOptions` once per tick inside `visualizeChunkGroupPerimeter(...)`, switched `activeVisualizations` to `ConcurrentHashMap`, and added `stopAll()` called from `ChunkClaimPlugin2.onDisable()`.

### 20. Blocking `Bukkit.getOfflinePlayer(String)` Still Present in `ChunkSettingsCommand.handleTrust`
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/commands/ChunkSettingsCommand.java` (line 212)
- **Issue:** `handleTrust()` still calls `Bukkit.getOfflinePlayer(targetPlayerName)` directly, allowing players to trigger blocking 2–5s Mojang API HTTP requests on the main thread with `/chunksettings trust <claim> <unknownName>`.
- **Task:** Replace with a local cached offline player lookup (`resolveCachedOfflinePlayer`) matching `ChunkAdminCommand`.
- **Status:** ✅ **FIXED** — Replaced blocking `Bukkit.getOfflinePlayer(targetPlayerName)` in `ChunkSettingsCommand.handleTrust()` with local `resolveCachedOfflinePlayer(name)`.

---

## 4. GUI, Command & Cross-Version Quality Issues

### 21. GUI Teleport Uses Wrong Permission (`chunkclaim.teleport` vs `ccp.teleport`) & Unsafe `findSafeY`
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/SettingsGUIListener.java` (lines 328–353, 413–425)
- **Issue:** Clicking Teleport in `/chunksettings` checks `chunkclaim.teleport` (`default: op`) instead of `ccp.teleport` (`default: true`), and uses a private `findSafeY()` (`getHighestBlockYAt`) that teleports players onto the Nether bedrock ceiling (`Y=128`) or into lava instead of using `ChunkTeleportCommand`'s safe scanner.
- **Task:** Check `ccp.teleport` (or `chunkclaim.teleport`) and delegate to `ChunkTeleportCommand` / `player.performCommand("chunktp " + claimName)`, removing duplicate `findSafeY()`.
- **Status:** ✅ **FIXED** — Updated `SettingsGUIListener` to accept `ccp.teleport` (alongside `chunkclaim.teleport` / op), delegate directly to `/chunktp <claimName>`, removed unsafe duplicate `findSafeY()`, and moved teleport sound playback into `ChunkTeleportCommand`.

### 22. `ArrayIndexOutOfBoundsException` in `SettingsGUI` When Player Has $\ge 54$ Claims or $\ge 54$ Online Players
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/gui/SettingsGUI.java` (lines 62–131, 244–306)
- **Issue:** `invSizeFor(...)` caps inventory size at `54`, but loops in `openClaims`, `openVisualize`, `openDelete`, `openTrust`, and `openTransfer` do not stop at `size - 2` (`52`), causing `inv.setItem(54, ...)` to throw `ArrayIndexOutOfBoundsException` at $\ge 55$ entries.
- **Task:** Cap loop index at `size - 1` (reserving slot `size - 1` for the Back button) or add GUI pagination.
- **Status:** ✅ **FIXED** — Added `if (i >= size - 1) break;` bounds guards across `openClaims`, `openVisualize`, `openDelete`, `openLanguage`, `openTrust`, and `openTransfer` in `SettingsGUI`.

### 23. Particle GUI Click Failure on `DUST` / `CHERRY_LEAVES` Across 1.19.4–1.20.4
- **Files:**
  - `src/main/java/org/ashin/chunkClaimPlugin2/gui/SettingsGUI.java` (line 164)
  - `src/main/java/org/ashin/chunkClaimPlugin2/listeners/SettingsGUIListener.java` (line 143)
  - `src/main/java/org/ashin/chunkClaimPlugin2/listeners/AdminSettingsGUIListener.java` (line 223)
- **Issue:** `SettingsGUI.openParticle()` uses `Material.valueOf(entry[1])` (crashing on 1.19.4 where `CHERRY_LEAVES` does not exist), and both `SettingsGUIListener` and `AdminSettingsGUIListener` validate particle clicks with raw `Particle.valueOf(name)` instead of `AdminSettingsGUI.resolveParticle(name)`, breaking `DUST` on 1.19.4–1.20.4.
- **Task:** Use `Material.matchMaterial(entry[1])` with `OAK_LEAVES` fallback in `SettingsGUI.openParticle()`, and validate particle clicks via `AdminSettingsGUI.resolveParticle(name)`.
- **Status:** ✅ **FIXED** — Switched `SettingsGUI.openParticle()` to `Material.matchMaterial` with `OAK_LEAVES` fallback, added `AdminSettingsGUI.isValidParticleName(...)`, wired it into `SettingsGUIListener`, `AdminSettingsGUIListener`, and `ChunkSettingsCommand`, and used `ConfigMigrator.getNonBlankString(...)`.

### 24. Fragile Display-Name Slot Scraping in `SettingsGUIListener` (`CLAIM_DETAILS` & `DELETE_CONFIRM`)
- **Files:**
  - `src/main/java/org/ashin/chunkClaimPlugin2/gui/SettingsGUI.java` (lines 187, 382)
  - `src/main/java/org/ashin/chunkClaimPlugin2/listeners/SettingsGUIListener.java` (lines 269–368)
- **Issue:** `openClaimDetails()` and `openDeleteConfirm()` pass `claimName == null` to `SettingsHolder`, forcing `SettingsGUIListener` to scrape `claimName` out of slot 11/13 display names.
- **Task:** Pass `claimName` directly into `new SettingsHolder(View.CLAIM_DETAILS, claimName)` and `new SettingsHolder(View.DELETE_CONFIRM, claimName)` and read `sh.claimName`.
- **Status:** ✅ **FIXED** — Passed `claimName` directly to `SettingsHolder` in `SettingsGUI.openClaimDetails` and `openDeleteConfirm`, updated `SettingsGUIListener` to read `sh.claimName` (with fallback), and cleaned up the `flagKey.replace("-", "-")` no-op.

### 25. Incomplete Fallback Array in `MessageManager.getAvailableLocales()` & Dead `WorldGuardHandler.java` Class
- **Files:**
  - `src/main/java/org/ashin/chunkClaimPlugin2/managers/MessageManager.java` (line 126)
  - `src/main/java/org/ashin/chunkClaimPlugin2/handlers/WorldGuardHandler.java`
- **Issue:**
  1. `MessageManager.getAvailableLocales()` omits `de_DE`, `pt_BR`, and `ru_RU` from its bundled JAR fallback array.
  2. `WorldGuardHandler.java` is dead unused code containing the legacy `__global__` bug and `e.printStackTrace()`.
- **Task:** Include all 7 bundled locales in `MessageManager.getAvailableLocales()`, and delete the unused `WorldGuardHandler.java` class.
- **Status:** ✅ **FIXED** — Updated `MessageManager.getAvailableLocales()` fallback array to include all 7 bundled locales (`en_US`, `es_ES`, `fr_FR`, `zh_CN`, `de_DE`, `pt_BR`, `ru_RU`) and removed dead `WorldGuardHandler.java`.

---

## 5. Spigot & Paper Compatibility (1.19.4–1.21.x / 26.x)

### 26. `org.spigotmc.event.entity.EntityMountEvent` Removed in Paper/Spigot 1.21+
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java` (lines 461–467)
- **Issue:** `onEntityMount` imports `org.spigotmc.event.entity.EntityMountEvent`, which moved to `org.bukkit.event.entity.EntityMountEvent` in 1.20.4 and was removed from `org.spigotmc` in newer Paper/Spigot builds. Because it sits inside `ChunkProtectionListener`, a missing class aborts `PluginManager.registerEvents(...)` with `NoClassDefFoundError` and disables **all** chunk protection listeners on startup.
- **Task:** Isolate mount handling into a dedicated dynamic listener that binds whichever `EntityMountEvent` class exists (`org.bukkit.event.entity.EntityMountEvent` or `org.spigotmc.event.entity.EntityMountEvent`) via `PluginManager.registerEvent(...)`, alongside standard Bukkit `VehicleEnterEvent`.
- **Status:** ✅ **FIXED** — Replaced direct `org.spigotmc.event.entity.EntityMountEvent` handler in `ChunkProtectionListener` with standard Bukkit `VehicleEnterEvent` and reflective `registerDynamicMountListener()` supporting both `org.bukkit.event.entity.EntityMountEvent` (1.20.4+) and `org.spigotmc.event.entity.EntityMountEvent` (1.19.4–1.20.2).

### 27. Async Thread-Safety Violations in `ChatRenameListener` (`AsyncPlayerChatEvent`)
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChatRenameListener.java` (lines 29–89)
- **Issue:** `AsyncPlayerChatEvent` runs off the main thread on Paper and Spigot, yet `onPlayerChat()` mutates Bukkit's unsynchronized `EntityMetadataStore` (`hasMetadata`/`getMetadata`/`removeMetadata`) and calls `messages.getFor(...)` (which accesses `MessageManager.playerData` and `PlaceholderAPI.setPlaceholders(...)` asynchronously).
- **Task:** Replace Bukkit entity metadata for rename/sell prompts with a thread-safe `ConcurrentHashMap<UUID, PendingPrompt>`, and dispatch all `messages.getFor(...)` / `player.sendMessage(...)` calls synchronously via `getScheduler().runTask(...)`.
- **Status:** ✅ **FIXED** — Created thread-safe `TextInputService` (`ConcurrentHashMap<UUID, PendingPrompt>`, 60s TTL), replaced all `EntityMetadata` usage in `SettingsGUIListener` and `ChatRenameListener`, dispatched all message/validation/mutation work onto the main thread via `runTask`, and cleaned up prompts on `PlayerQuitEvent` and plugin disable.

### 28. `api-version: '1.13'` Forces Legacy Commodore Bytecode Rewriting on Paper/Spigot
- **Files:**
  - `build.gradle` (lines 60–61)
  - `src/main/resources/plugin.yml` (line 4)
- **Issue:** `build.gradle` expands `apiVersion: '1.13'` into `plugin.yml` despite targeting `1.19.4+`, forcing Paper and Spigot's legacy Commodore bytecode rewriter over every plugin class at startup.
- **Task:** Update `apiVersion` in `build.gradle` from `'1.13'` to `'1.19'` to match the `1.19.4+` baseline.
- **Status:** ✅ **FIXED** — Updated `apiVersion` in `build.gradle` `processResources` from `'1.13'` to `'1.19'`.

### 29. `ItemClaimListener` Missing `ignoreCancelled = true` & Doesn't Cancel Right-Click Tool Action
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ItemClaimListener.java` (lines 30–150)
- **Issue:** `onPlayerInteract` lacks `ignoreCancelled = true` (causing duplicate messages after `ChunkProtectionListener` cancels an interact) and never calls `event.setCancelled(true)` when claiming with the tool (allowing vanilla shovel path-flattening or container opening on the same click).
- **Task:** Add `ignoreCancelled = true` and call `event.setCancelled(true)` when the claim item handles a click.
- **Status:** ✅ **FIXED** — Set `ItemClaimListener.onPlayerInteract` to `EventPriority.HIGHEST`, skipped `RIGHT_CLICK_BLOCK` events already denied (`useInteractedBlock() == DENY`) while keeping `RIGHT_CLICK_AIR` functional, and called `event.setCancelled(true)` so the claim tool does not trigger vanilla actions like dirt-path flattening or opening containers.

### 30. Missing `ignoreCancelled = true` Across `ChunkProtectionListener` Event Handlers
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java` (lines 56–696)
- **Issue:** Core protection handlers (`onBlockBreak`, `onBlockPlace`, `onBucketEmpty`, `onBucketFill`, `onPlayerInteract`, `onEntityDamageByEntity`, `onBlockBurn`, `onBlockIgnite`, `onBlockSpread`, `onVehicleDestroy`, `onPlayerInteractEntity`, `onArmorStandManipulate`, `onHangingBreak`, `onHangingPlace`, `onEntityChangeBlock`, `onEntityExplode`, `onBlockExplode`, `onCreatureSpawn`, and `onPvP`) omit `ignoreCancelled = true`, causing duplicate deny messages and redundant work when WorldGuard or another plugin already cancelled the event.
- **Task:** Add `ignoreCancelled = true` to all appropriate protection event handlers.
- **Status:** ✅ **FIXED** — Added `ignoreCancelled = true` across all 19 remaining protection handlers in `ChunkProtectionListener` so already-cancelled events from WorldGuard or other plugins do not trigger duplicate deny messages or redundant work.

### 31. Paper Separate Entity-Chunk Loading & Async `OfflinePlayer` / `Location` Access
- **Files:**
  - `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java` (lines 732–735)
  - `src/main/java/org/ashin/chunkClaimPlugin2/placeholders/ChunkClaimExpansion.java` (lines 65–78)
- **Issue:**
  1. On Paper 1.17+, `world.isChunkLoaded(cx, cz)` can return `true` even when entity slices are not loaded/ticking, causing `startMobEntryTask()` to query `chunk.getEntities()` needlessly on non-ticking border chunks.
  2. `ChunkClaimExpansion.onRequest(...)` runs on async scoreboard/tablist threads while accessing `player.getLocation()` and `Bukkit.getOfflinePlayer(owner).getName()` directly.
- **Task:** Guard `mob-entry` entity scans with `chunk.isEntitiesLoaded()` (via reflection/compatibility check) and cache known owner `UUID -> name` mappings in `ChunkManager` for lock-free async placeholder lookups.
- **Status:** ✅ **FIXED** — Added reflective `Chunk#isEntitiesLoaded()` guard in `ChunkProtectionListener.startMobEntryTask()`, seeded `knownOwnerNames` in `ChunkManager.rebuildIndexes()` and `PlayerJoinLocaleListener`, and switched `ChunkClaimExpansion`, `PlayerMoveListener`, `CheckChunkCommand`, and `ClaimTradeCommand` to prefer cached owner names without async `getOfflinePlayer` lookups.

### 32. `Sound` Enum-to-Interface Change (1.21.3+) & Pure CraftBukkit ActionBar Fallback
- **Files:**
  - `src/main/java/org/ashin/chunkClaimPlugin2/gui/SettingsGUI.java` (lines 405–409)
  - `src/main/java/org/ashin/chunkClaimPlugin2/gui/AdminSettingsGUI.java` (lines 306–310)
  - `src/main/java/org/ashin/chunkClaimPlugin2/listeners/SettingsGUIListener.java` (line 349)
  - `src/main/java/org/ashin/chunkClaimPlugin2/commands/ClaimTradeCommand.java` (lines 273–275)
  - `src/main/java/org/ashin/chunkClaimPlugin2/listeners/PlayerMoveListener.java` (lines 150–156)
- **Issue:**
  1. `org.bukkit.Sound` became an `interface` in Spigot/Paper 1.21.3+; direct enum constant access relies on runtime bytecode rewriting and silently drops sounds via `catch (Throwable)` if compatibility fails.
  2. `PlayerMoveListener.sendActionBar()` relies on `player.spigot()` / Bungee `ChatMessageType`, which is unavailable on pure CraftBukkit (spamming chat instead).
- **Task:** Route GUI/teleport/trade sounds through a shared string/registry-safe helper (`playSound(loc, "minecraft:...", ...)`), and ensure action-bar delivery works cleanly across Spigot and Paper.
- **Status:** ✅ **FIXED** — Added `SoundUtil` using `"minecraft:..."` string keys (no `org.bukkit.Sound` enum/interface coupling) across `SettingsGUI`, `AdminSettingsGUI`, `ClaimTradeCommand`, and `ChunkTeleportCommand`; updated `PlayerMoveListener.sendActionBar()` with reflective Adventure `sendActionBar` fallback instead of spamming chat.

---

## 6. Additional Bugs Found in Deep Audit

### 33. `config.yml` Line 79 Missing Space Before `#` (`interact-stonecutter`)
- **Files:**
  - `src/main/resources/config.yml` (line 79)
  - `src/main/java/org/ashin/chunkClaimPlugin2/config/ConfigMigrator.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/managers/ChunkManager.java`
- **Issue:** `interact-stonecutter: true# Lock workbenches, anvils, and utility blocks` lacks whitespace before `#`, causing SnakeYAML to parse it as a string `"true# ..."` and `getBoolean(...)` to return `false` by default (leaving crafting tables, anvils, and stonecutters unprotected).
- **Task:** Add a space before `#` in `config.yml`, bump `config-version` to `3`, normalize `"true#..."` strings during migration, and handle them defensively in `ChunkManager.reloadConfigCache()`.
- **Status:** ✅ **FIXED** — Fixed `interact-stonecutter: true # ...` whitespace in `config.yml`, bumped `config-version` to `3` in `config.yml` and `ConfigMigrator`, normalized malformed `"true#..."`/`"false#..."` flag strings on migration, and added `ChunkManager.readFlagBoolean(...)` defensive parsing.

### 34. Case-Insensitive Claim Name Split Bug in `/chunkexpand` & Commands
- **Files:**
  - `src/main/java/org/ashin/chunkClaimPlugin2/managers/ChunkManager.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/commands/ChunkExpandCommand.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/commands/ChunkSettingsCommand.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/commands/ClaimTradeCommand.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/commands/UnclaimChunkCommand.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/commands/ChunkTeleportCommand.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/commands/VisualizeChunkCommand.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/listeners/PlayerMoveListener.java`
- **Issue:** Expanding `"Base"` using `/chunkexpand base` stores `"base"` on the new chunk, creating duplicate case-variant entries in claim lists and triggering spurious greeting transitions when walking across chunks in the same group.
- **Task:** Add `ChunkManager.resolveCanonicalClaimName(UUID, String)`, apply it across commands, deduplicate `getPlayerClaimNames` case-insensitively, and compare claim names case-insensitively in `PlayerMoveListener`.
- **Status:** ✅ **FIXED** — Added `ChunkManager.resolveCanonicalClaimName(UUID, String)`, deduplicated `getPlayerClaimNames` case-insensitively, applied canonical casing across `/chunkexpand`, `/chunksettings`, `/claimtrade`, `/unclaimchunk`, `/chunktp`, and `/visualizechunk`, and switched `PlayerMoveListener` to `equalsIgnoreCase`.

### 35. WorldGuard Soft-Depend Crash When Installed but Disabled
- **Files:**
  - `src/main/java/org/ashin/chunkClaimPlugin2/managers/ChunkManager.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/handlers/WG7WorldGuardBridge.java`
- **Issue:** `ChunkManager` checks `getPlugin("WorldGuard") != null` instead of `isPluginEnabled("WorldGuard")`, and `WG7WorldGuardBridge.canClaimChunk(...)` has no defensive guard if WorldGuard fails to initialize or throws at runtime.
- **Task:** Check `isPluginEnabled("WorldGuard")` with fallback to `NoopWorldGuardBridge`, and wrap `WG7WorldGuardBridge.canClaimChunk(...)` in defensive null/`try-catch` guards.
- **Status:** ✅ **FIXED** — Updated `ChunkManager` to check `isPluginEnabled("WorldGuard")` with `Throwable` fallback to `NoopWorldGuardBridge`, and guarded `WG7WorldGuardBridge.canClaimChunk(...)` against null instances and runtime errors.

### 36. Splash & Lingering Potion PvP / Animal Grief Bypass
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java`
- **Issue:** `PotionSplashEvent` and `LingeringPotionSplashEvent` are not handled, allowing visitors to bypass `block-pvp` and `mob-protection` using splash/lingering potions of Harming, Poison, Weakness, Slowness, etc.
- **Task:** Register both events and neutralize harmful potion intensities/clouds against protected players and non-hostile entities.
- **Status:** ✅ **FIXED** — Registered `onPotionSplash(PotionSplashEvent)` and `onLingeringPotionSplash(LingeringPotionSplashEvent)` in `ChunkProtectionListener` with `isHarmfulPotionEffect(...)` matching legacy and 1.20.5+ effect names.

### 37. Cross-Border Multi-Block Placement Bypass (`BlockMultiPlaceEvent`)
- **File:** `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java`
- **Issue:** `onBlockPlace` only checks `event.getBlock().getChunk()`, allowing beds or double-height blocks placed at a chunk border to place their second half inside a neighboring claimed chunk.
- **Task:** In `onBlockPlace`, also validate every `BlockState` chunk in `BlockMultiPlaceEvent#getReplacedBlockStates()`.
- **Status:** ✅ **FIXED** — Updated `onBlockPlace` in `ChunkProtectionListener` to validate all replaced block state chunks for `BlockMultiPlaceEvent` (beds, doors, tall plants).

### 38. Missing `ccp.admin.unclaim` Handling, Claim-Name Tab Completion & Persistence Warning Logs
- **Files:**
  - `src/main/java/org/ashin/chunkClaimPlugin2/commands/ChunkAdminCommand.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/commands/ClaimNameTabCompleter.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/ChunkClaimPlugin2.java`
  - `src/main/resources/plugin.yml`
  - `src/main/java/org/ashin/chunkClaimPlugin2/managers/MessageManager.java`
- **Issue:** Senders with `ccp.admin.unclaim` cannot run `/chunkadmin unclaim`/`unclaimplayer` without full `chunkclaim.admin`; `/unclaimchunk`, `/chunkexpand`, `/chunktp`, and `/visualizechunk` lack claim-name tab completion; `plugin.yml` usages are outdated; and `MessageManager` silently swallows `IOException` on `playerdata.yml` saves.
- **Task:** Allow `ccp.admin.unclaim` on unclaim subcommands, add `ClaimNameTabCompleter`, update `plugin.yml` usages, and log warnings when `playerdata.yml` fails to save.
- **Status:** ✅ **FIXED** — Allowed `ccp.admin.unclaim` on `/chunkadmin unclaim`/`unclaimplayer` (with tab completion), removed hard command-level `chunkclaim.admin` block from `plugin.yml`, added `ClaimNameTabCompleter` for `/unclaimchunk`, `/chunkexpand`, `/chunktp`, and `/visualizechunk`, updated `plugin.yml` usages, and logged warnings on `playerdata.yml` save failures in `MessageManager`.

---

## 7. User-Requested Features for v0.9.0

### 39. Expanded PlaceholderAPI Suite
- **Files:**
  - `src/main/java/org/ashin/chunkClaimPlugin2/placeholders/ChunkClaimExpansion.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/ChunkClaimPlugin2.java`
- **Task:** Inject `EconomyManager` into `ChunkClaimExpansion` and add aliases (`%ccp_chunks%`, `%ccp_chunkname%`, `%ccp_chunkowner%`), owner UUID (`%ccp_chunk_owner_uuid%` / `%ccp_chunkowner_uuid%`), underscore-safe world totals (`%ccp_<world>_totalchunks%`, `%ccp_total_chunks_<world>%`), per-player world totals (`%ccp_chunks_<world>%`, `%ccp_<world>_chunks%`), `%ccp_remaining_claims%`, `%ccp_next_cost%`, `%ccp_next_cost_formatted%`, `%ccp_can_afford%`, and `%ccp_can_claim_here%`, backed by `O(1)` indexes in `ChunkManager`.
- **Status:** ✅ **IMPLEMENTED** — Injected `EconomyManager` into `ChunkClaimExpansion` and implemented all requested aliases, owner UUID, underscore-safe world & per-player world counters, remaining claims, next chunk cost (raw & formatted), `can_afford`, and `can_claim_here` backed by `O(1)` `ChunkManager` indexes.

### 40. Wilderness Protection ("Plot Mode")
- **Files:**
  - `src/main/resources/config.yml`
  - `src/main/java/org/ashin/chunkClaimPlugin2/config/ConfigMigrator.java`
  - `src/main/resources/plugin.yml`
  - `src/main/java/org/ashin/chunkClaimPlugin2/managers/ChunkManager.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/listeners/ChunkProtectionListener.java`
  - `src/main/resources/lang/messages_*.yml` (all 7 locales)
- **Task:** Add `wilderness-protection` configuration (disabled by default, per-world scoping, break/place/interact/buckets/explosions/outward-spread flags), `ccp.wilderness.build` (`default: op`) permission, outward claim-to-wilderness spread blocking, and localized wilderness denial messages.
- **Status:** ✅ **IMPLEMENTED** — Added `wilderness-protection` section to `config.yml` and `ConfigMigrator`, `ccp.wilderness.build` permission in `plugin.yml`, cached `ChunkManager.isWildernessProtected(world, action)`, action-aware wilderness protection + outward spread/explosion blocking in `ChunkProtectionListener`, and localized `deny-wilderness-break`/`place`/`interact` keys across all 7 locale files.

### 41. Native Paper 1.21.6+ Dialog UI Adapter & Pre-Checked GUI Claim Button
- **Files:**
  - `src/main/resources/config.yml`
  - `src/main/java/org/ashin/chunkClaimPlugin2/config/ConfigMigrator.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/input/TextInputService.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/input/PaperDialogInputService.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/gui/SettingsGUI.java`
  - `src/main/java/org/ashin/chunkClaimPlugin2/listeners/SettingsGUIListener.java`
  - `src/main/resources/lang/messages_*.yml` (all 7 locales)
- **Task:** Add `ui.input-mode: AUTO` config, a reflective Paper 1.21.6+ Dialog API adapter with seamless thread-safe chat fallback, and a "Claim Current Chunk" button in `/chunksettings` that runs all pre-flight checks (claimed, disabled world, limit, WorldGuard, affordability) before opening the naming prompt.
- **Status:** ✅ **IMPLEMENTED** — Added `ui.input-mode: AUTO` to `config.yml` and `ConfigMigrator`, created reflective zero-dep `PaperDialogInputService` integrated into `TextInputService.promptText(...)` with seamless chat fallback, added a pre-checked "Claim Current Chunk" button in `SettingsGUI.openHome` and `SettingsGUIListener`, and added localized keys across all 7 locale files.

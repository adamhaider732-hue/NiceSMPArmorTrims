package com.nicesmp.armortrims;

import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.*;
import org.bukkit.util.Vector;

import java.util.*;

public class ArmorTrimsListener implements Listener {

    private final ArmorTrimsPlugin plugin;
    // Tracks charged players (copper trim)
    private final Set<UUID> chargedPlayers = new HashSet<>();
    // Tracks still time for amethyst trim (UUID -> ticks stood still)
    private final Map<UUID, Integer> stillTicks = new HashMap<>();
    private final Map<UUID, Location> lastLocation = new HashMap<>();
    // Tracks resin shield cooldown
    private final Map<UUID, Long> resinCooldown = new HashMap<>();
    // FIX: Track which players are currently glowing due to amethyst trim
    // Key = amethyst wearer UUID, Value = set of player UUIDs they made glow
    private final Map<UUID, Set<UUID>> amethystGlowTargets = new HashMap<>();

    public ArmorTrimsListener(ArmorTrimsPlugin plugin) {
        this.plugin = plugin;
        // Tick-based still detection for amethyst
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::checkStillness, 5L, 5L);
    }

    // =========================================================
    // FIX #1 & #3: Clear ALL effects on death (PvP and PvE)
    // This fixes strength not dropping on PvP death AND
    // amethyst glow persisting after the wearer dies
    // =========================================================
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerDeath(PlayerDeathEvent event) {
        Player dead = event.getEntity();
        UUID deadUUID = dead.getUniqueId();

        // Clear all active potion effects from the dead player
        for (PotionEffect effect : dead.getActivePotionEffects()) {
            dead.removePotionEffect(effect.getType());
        }

        // Remove copper charge if they had one
        chargedPlayers.remove(deadUUID);

        // Clear resin cooldown
        resinCooldown.remove(deadUUID);

        // FIX #3: If dead player was an amethyst wearer, remove glow from all their targets
        Set<UUID> targets = amethystGlowTargets.remove(deadUUID);
        if (targets != null) {
            for (UUID targetUUID : targets) {
                Player target = plugin.getServer().getPlayer(targetUUID);
                if (target != null && target.isOnline()) {
                    // Only remove glow if no OTHER amethyst wearer is also tracking them
                    boolean stillTracked = false;
                    for (Map.Entry<UUID, Set<UUID>> entry : amethystGlowTargets.entrySet()) {
                        if (entry.getValue().contains(targetUUID)) {
                            stillTracked = true;
                            break;
                        }
                    }
                    if (!stillTracked) {
                        target.setGlowing(false);
                    }
                }
            }
        }

        // FIX #3: Also remove glow from the dead player if they were glowing
        // from someone else's amethyst trim
        dead.setGlowing(false);

        // Clean up tracking maps
        stillTicks.remove(deadUUID);
        lastLocation.remove(deadUUID);
    }

    // FIX: Also clean up on player quit
    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        chargedPlayers.remove(uuid);
        resinCooldown.remove(uuid);
        stillTicks.remove(uuid);
        lastLocation.remove(uuid);

        // Remove glow from targets if this player was an amethyst wearer
        Set<UUID> targets = amethystGlowTargets.remove(uuid);
        if (targets != null) {
            for (UUID targetUUID : targets) {
                Player target = plugin.getServer().getPlayer(targetUUID);
                if (target != null && target.isOnline()) {
                    boolean stillTracked = false;
                    for (Map.Entry<UUID, Set<UUID>> entry : amethystGlowTargets.entrySet()) {
                        if (entry.getValue().contains(targetUUID)) {
                            stillTracked = true;
                            break;
                        }
                    }
                    if (!stillTracked) {
                        target.setGlowing(false);
                    }
                }
            }
        }

        // Also remove glow from the quitting player
        event.getPlayer().setGlowing(false);
    }

    // FIX: Clean up on respawn too - ensure no lingering effects
    @EventHandler
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        // Schedule 1 tick later since respawn hasn't fully processed yet
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            // Clear any lingering potion effects
            for (PotionEffect effect : player.getActivePotionEffects()) {
                player.removePotionEffect(effect.getType());
            }
            // Clear glow
            player.setGlowing(false);
        }, 1L);
    }

    // -----------------------------------------
    // IRON TRIM - Knockback immunity
    // -----------------------------------------
    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.HIGH)
    public void onKnockback(EntityKnockbackEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        if (!"iron".equals(TrimHelper.getFullSetTrimMaterial(player))) return;
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerVelocity(PlayerVelocityEvent event) {
        Player player = event.getPlayer();
        if (!"iron".equals(TrimHelper.getFullSetTrimMaterial(player))) return;
        Vector current = player.getVelocity();
        Vector newVel = event.getVelocity();
        event.setVelocity(new Vector(current.getX(), newVel.getY() < 0 ? newVel.getY() : current.getY(), current.getZ()));
    }

    // -----------------------------------------
    // GOLD TRIM - Piglin truce
    // -----------------------------------------
    @EventHandler
    public void onPiglinTarget(EntityTargetEvent event) {
        if (!(event.getTarget() instanceof Player player)) return;
        if (!(event.getEntity() instanceof Piglin || event.getEntity() instanceof PiglinBrute)) return;
        if (!"gold".equals(TrimHelper.getFullSetTrimMaterial(player))) return;
        event.setCancelled(true);
    }

    // -----------------------------------------
    // DIAMOND TRIM - Fatal shatter explosion
    // -----------------------------------------
    @EventHandler(priority = EventPriority.HIGH)
    public void onFatalDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        if (!"diamond".equals(TrimHelper.getFullSetTrimMaterial(player))) return;

        double finalHealth = player.getHealth() - event.getFinalDamage();
        if (finalHealth > 0) return;

        event.setCancelled(true);
        player.setHealth(4.0);

        Location loc = player.getLocation();
        loc.getWorld().playSound(loc, Sound.ENTITY_GENERIC_EXPLODE, 1.5f, 1.2f);
        loc.getWorld().spawnParticle(Particle.EXPLOSION, loc, 5);

        for (Entity nearby : player.getNearbyEntities(5, 5, 5)) {
            if (nearby == player) continue;
            Vector dir = nearby.getLocation().toVector()
                    .subtract(loc.toVector()).normalize().multiply(2.5);
            dir.setY(0.5);
            nearby.setVelocity(dir);
            if (nearby instanceof LivingEntity le) {
                le.damage(6.0, player);
            }
        }

        // Destroy the armor set
        player.getInventory().setHelmet(null);
        player.getInventory().setChestplate(null);
        player.getInventory().setLeggings(null);
        player.getInventory().setBoots(null);
        player.sendMessage(ChatColor.AQUA + "Your diamond-trimmed armor shattered, saving your life!");
    }

    // -----------------------------------------
    // NETHERITE TRIM - 50% projectile nullify + reduced crit damage
    // -----------------------------------------
    @EventHandler(priority = EventPriority.HIGH)
    public void onProjectileHit(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        if (!(event.getDamager() instanceof Projectile)) return;
        if (!"netherite".equals(TrimHelper.getFullSetTrimMaterial(player))) return;

        if (Math.random() < 0.5) {
            event.setCancelled(true);
            if (event.getDamager() instanceof Arrow) {
                player.getWorld().dropItemNaturally(player.getLocation(),
                        new ItemStack(Material.ARROW));
            }
            player.sendActionBar(ChatColor.GRAY + "Projectile deflected!");
            return;
        }

        // Reduce incoming critical hit damage by 40%
        if (event.getDamager() instanceof Player attacker) {
            if (attacker.getFallDistance() > 0) {
                event.setDamage(event.getDamage() * 0.6);
            }
        }
    }

    // -----------------------------------------
    // COPPER TRIM - Lightning charge attack
    // -----------------------------------------
    @EventHandler
    public void onLightningStrike(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        if (!(event.getDamager() instanceof LightningStrike)) return;
        if (!"copper".equals(TrimHelper.getFullSetTrimMaterial(player))) return;

        chargedPlayers.add(player.getUniqueId());
        player.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 1200, 1, false, true, true));
        player.sendMessage(ChatColor.YELLOW + "You are charged! Your next attack will call lightning!");

        plugin.getServer().getScheduler().runTaskLater(plugin, () ->
                chargedPlayers.remove(player.getUniqueId()), 1200L);
    }

    @EventHandler
    public void onChargedAttack(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player attacker)) return;
        if (!chargedPlayers.contains(attacker.getUniqueId())) return;
        if (!"copper".equals(TrimHelper.getFullSetTrimMaterial(attacker))) return;

        chargedPlayers.remove(attacker.getUniqueId());
        event.setDamage(event.getDamage() * 2.0);

        if (event.getEntity() instanceof LivingEntity target) {
            target.getWorld().strikeLightningEffect(target.getLocation());
            target.setFireTicks(100);
        }
        attacker.sendMessage(ChatColor.YELLOW + "Lightning strike!");
    }

    // -----------------------------------------
    // AMETHYST TRIM - See entities through walls
    // FIX #3: Now properly tracks glow targets and cleans up
    // -----------------------------------------
    private void checkStillness() {
        // First, collect all current amethyst wearers
        Set<UUID> currentAmethystWearers = new HashSet<>();

        for (Player player : plugin.getServer().getOnlinePlayers()) {
            UUID uuid = player.getUniqueId();

            if (!"amethyst".equals(TrimHelper.getFullSetTrimMaterial(player))) {
                // Player is NOT wearing amethyst - clean up if they were before
                if (stillTicks.containsKey(uuid) || amethystGlowTargets.containsKey(uuid)) {
                    stillTicks.remove(uuid);
                    lastLocation.remove(uuid);

                    // Remove glow from all their tracked targets
                    Set<UUID> targets = amethystGlowTargets.remove(uuid);
                    if (targets != null) {
                        for (UUID targetUUID : targets) {
                            Player target = plugin.getServer().getPlayer(targetUUID);
                            if (target != null && target.isOnline()) {
                                // Only unglow if no other amethyst wearer is tracking them
                                boolean stillTracked = false;
                                for (Map.Entry<UUID, Set<UUID>> entry : amethystGlowTargets.entrySet()) {
                                    if (entry.getValue().contains(targetUUID)) {
                                        stillTracked = true;
                                        break;
                                    }
                                }
                                if (!stillTracked) {
                                    target.setGlowing(false);
                                }
                            }
                        }
                    }
                }
                continue;
            }

            currentAmethystWearers.add(uuid);
            Location current = player.getLocation();
            Location last = lastLocation.get(uuid);

            if (last != null && current.distanceSquared(last) < 0.01) {
                int ticks = stillTicks.getOrDefault(uuid, 0) + 5;
                stillTicks.put(uuid, ticks);

                // 1.5 seconds crouching OR 3 seconds standing still
                int threshold = player.isSneaking() ? 30 : 60;
                if (ticks >= threshold) {
                    Set<UUID> newTargets = new HashSet<>();
                    for (Entity e : player.getNearbyEntities(25, 25, 25)) {
                        if (e instanceof Player target && e != player) {
                            target.setGlowing(true);
                            newTargets.add(target.getUniqueId());
                        }
                    }

                    // Remove glow from entities that moved out of range
                    Set<UUID> oldTargets = amethystGlowTargets.getOrDefault(uuid, Collections.emptySet());
                    for (UUID oldTarget : oldTargets) {
                        if (!newTargets.contains(oldTarget)) {
                            Player target = plugin.getServer().getPlayer(oldTarget);
                            if (target != null && target.isOnline()) {
                                boolean stillTracked = false;
                                for (Map.Entry<UUID, Set<UUID>> entry : amethystGlowTargets.entrySet()) {
                                    if (!entry.getKey().equals(uuid) && entry.getValue().contains(oldTarget)) {
                                        stillTracked = true;
                                        break;
                                    }
                                }
                                if (!stillTracked) {
                                    target.setGlowing(false);
                                }
                            }
                        }
                    }

                    amethystGlowTargets.put(uuid, newTargets);
                    player.sendActionBar(ChatColor.WHITE + "Entity vision active");
                }
            } else {
                // Player moved - reset stillness and remove glow from targets
                stillTicks.put(uuid, 0);
                Set<UUID> targets = amethystGlowTargets.remove(uuid);
                if (targets != null) {
                    for (UUID targetUUID : targets) {
                        Player target = plugin.getServer().getPlayer(targetUUID);
                        if (target != null && target.isOnline()) {
                            boolean stillTracked = false;
                            for (Map.Entry<UUID, Set<UUID>> entry : amethystGlowTargets.entrySet()) {
                                if (entry.getValue().contains(targetUUID)) {
                                    stillTracked = true;
                                    break;
                                }
                            }
                            if (!stillTracked) {
                                target.setGlowing(false);
                            }
                        }
                    }
                }
            }
            lastLocation.put(uuid, current.clone());
        }
    }

    // -----------------------------------------
    // LAPIS TRIM - +50% XP from orbs
    // -----------------------------------------
    @EventHandler
    public void onExpPickup(PlayerExpChangeEvent event) {
        Player player = event.getPlayer();
        if (!"lapis".equals(TrimHelper.getFullSetTrimMaterial(player))) return;
        event.setAmount((int) (event.getAmount() * 1.5));
    }

    // -----------------------------------------
    // RESIN TRIM - Thorns reflection + regen on low health
    // -----------------------------------------
    @EventHandler(priority = EventPriority.HIGH)
    public void onResinDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        if (!"resin".equals(TrimHelper.getFullSetTrimMaterial(player))) return;

        // Reflect 30% of melee damage back to attacker
        if (event.getDamager() instanceof LivingEntity attacker && !(event.getDamager() instanceof Projectile)) {
            double reflect = event.getFinalDamage() * 0.3;
            if (reflect > 0.5) {
                attacker.damage(reflect);
                player.getWorld().spawnParticle(
                    Particle.CRIT, player.getLocation().add(0, 1, 0),
                    8, 0.3, 0.5, 0.3, 0.05
                );
            }
        }

        // If player falls below 6 hearts after this hit, trigger regen (30s cooldown)
        double newHealth = player.getHealth() - event.getFinalDamage();
        if (newHealth > 0 && newHealth <= 12.0) {
            long now = System.currentTimeMillis();
            long last = resinCooldown.getOrDefault(player.getUniqueId(), 0L);
            if (now - last > 30000) {
                resinCooldown.put(player.getUniqueId(), now);
                plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                    player.addPotionEffect(new PotionEffect(
                        PotionEffectType.REGENERATION, 100, 1, false, true, true
                    ));
                    player.sendActionBar(ChatColor.RED + "Resin regeneration activated!");
                    player.getWorld().spawnParticle(
                        Particle.HEART, player.getLocation().add(0, 1, 0),
                        6, 0.4, 0.4, 0.4
                    );
                }, 1L);
            }
        }
    }
}

package com.feastandfamine.paper;

import com.destroystokyo.paper.entity.ai.VanillaGoal;
import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import com.feastandfamine.common.config.HardshipConfig.Champion;
import com.feastandfamine.common.config.HardshipConfig.Weapon;
import com.feastandfamine.common.hardship.Foe;
import com.feastandfamine.common.hardship.Hardship;
import com.feastandfamine.common.hardship.LootDirector;
import com.feastandfamine.common.hardship.SpawnDirector;
import com.feastandfamine.common.hardship.Tags;
import com.feastandfamine.common.hardship.WeaponAnvil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Illusioner;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Trident;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.enchantment.PrepareItemEnchantEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.weather.LightningStrikeEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.Repairable;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** Connects Bukkit's events to {@link Hardship}. Each runs on the thread that owns what it is about. */
final class HardshipListener implements Listener {

    private static final EquipmentSlot[] SLOTS = {EquipmentSlot.HAND, EquipmentSlot.OFF_HAND, EquipmentSlot.HEAD, EquipmentSlot.CHEST,
            EquipmentSlot.LEGS, EquipmentSlot.FEET};

    /** Leaves that are decaying on this thread right now: their drops are spawned immediately after. */
    private record Decay(World world, int x, int y, int z, Material leaves, long time) {}

    /** One of the mod's tridents that has just landed on this thread. */
    private record Landing(Location at, long time) {}

    private final Hardship hardship;
    private final PaperHardship platform;
    private final ThreadLocal<Decay> decay = new ThreadLocal<>();
    private final ThreadLocal<Landing> landing = new ThreadLocal<>();

    HardshipListener(Hardship hardship, PaperHardship platform) {
        this.hardship = hardship;
        this.platform = platform;
    }

    // --- spawns --------------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEat(PlayerItemConsumeEvent event) {
        String marker = PaperItems.marker(event.getItem());
        if (marker != null) hardship.eats(event.getPlayer().getUniqueId(), marker);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerDeath(PlayerDeathEvent event) { hardship.playerDied(event.getEntity().getUniqueId()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent event) {
        if (!(event.getEntity() instanceof Mob mob) || !(mob instanceof Enemy) || Tags.ours(mob.getScoreboardTags())) return;
        switch (event.getSpawnReason()) {
            case SPAWNER, TRIAL_SPAWNER, SPAWNER_EGG, DISPENSE_EGG -> mob.addScoreboardTag(Tags.ARTIFICIAL);
            case NATURAL -> {
                Location at = event.getLocation();
                SpawnDirector.Decision d = hardship.spawns().decide(new SpawnDirector.Spawn(mob.getType().getKey().toString(),
                        at.getWorld().getKey().toString(), at.getX(), at.getY(), at.getZ(), at.getBlock().isLiquid()));
                if (d.keep()) return;
                if (d.mob() != null) {
                    if (platform.spawnNaturally(at, d.mob(), d.profile()) != null) event.setCancelled(true);
                    return;
                }
                if (d.profile() != null) {
                    PaperBody.apply(d.profile(), mob);
                    hardship.spawns().arrived(d, new PaperBody(platform, mob));
                }
                if (d.extra()) at.getWorld().spawn(at, mob.getType().getEntityClass(), CreatureSpawnEvent.SpawnReason.CUSTOM);
            }
            default -> { }
        }
    }

    /** Players see images of an invisible Illusioner, also inside walls, and not where it is. So it stays visible. */
    @EventHandler
    public void onIllusioner(EntityAddToWorldEvent event) {
        if (event.getEntity() instanceof Illusioner illusioner && hardship.view().config().hardship().enabled()) {
            Bukkit.getMobGoals().removeGoal(illusioner, VanillaGoal.ILLUSIONER_MIRROR_SPELL);
        }
    }

    @EventHandler
    public void onLoad(EntitiesLoadEvent event) {
        for (Entity e : event.getEntities()) loaded(e);
    }

    void loaded(Entity e) {
        if (!(e instanceof Mob mob) || !Tags.ours(mob.getScoreboardTags())) return;
        hardship.loaded(new PaperBody(platform, mob), mob.getScoreboardTags());
        String id = Tags.championId(mob.getScoreboardTags());
        Champion c = id == null ? null : hardship.view().config().champions().get(id);
        if (c != null) platform.outlines().color(mob, c.color().glow);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        platform.outlines().joined(event.getPlayer());
    }

    // --- fights --------------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        Entity victim = event.getEntity();
        Entity cause = event.getDamageSource().getCausingEntity();
        boolean projectile = event instanceof EntityDamageByEntityEvent by && by.getDamager() instanceof Projectile;
        if (victim instanceof Player player) {
            if (!(cause instanceof Mob mob) || !Tags.ours(mob.getScoreboardTags())) return;
            event.setDamage(hardship.playerHurt(mob.getUniqueId(), mob.getType().getKey().toString(), mob.getScoreboardTags(), projectile,
                    new PaperFoe(player), event.getDamage()));
            return;
        }
        if (!(victim instanceof Mob mob) || !Tags.ours(mob.getScoreboardTags())) return;
        if (event.getCause() == EntityDamageEvent.DamageCause.KILL || event.getCause() == EntityDamageEvent.DamageCause.VOID) return;
        Foe by = cause instanceof Player p ? new PaperFoe(p) : null;
        double counts = hardship.mobHurt(mob.getUniqueId(), mob.getScoreboardTags(), by, by != null && event.getDamageSource().getDirectEntity() == cause,
                event.getDamage());
        if (counts < 0) {
            event.setCancelled(true);
            PaperBody copy = new PaperBody(platform, mob);
            copy.sound("minecraft:block.glass.break", 0.8, 1.3);
            copy.particles("minecraft:poof", copy.x(), copy.y() + 1, copy.z(), 16, 0.4);
            copy.remove();
        } else {
            event.setDamage(counts);
        }
    }

    // --- loot ----------------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        LivingEntity dead = event.getEntity();
        if (!(dead instanceof Enemy) && !Tags.ours(dead.getScoreboardTags())) return;
        Set<String> tags = Set.copyOf(dead.getScoreboardTags());
        if (tags.contains(Tags.DECOY)) {
            event.getDrops().clear();
            event.setDroppedExp(0);
            return;
        }
        Player killer = dead.getKiller();
        int looting = killer == null ? 0 : killer.getInventory().getItemInMainHand().getEnchantmentLevel(Enchantment.LOOTING);
        LootDirector.Drops drops = hardship.died(new LootDirector.Death(dead.getUniqueId(), dead.getType().getKey().toString(),
                dead.getWorld().getKey().toString(), dead.getX(), dead.getY(), dead.getZ(), killer == null ? null : killer.getUniqueId(),
                killer == null ? null : killer.getName(), looting, tags));
        for (var item : drops.items()) {
            ItemStack stack = PaperItems.create(item);
            if (!stack.isEmpty()) event.getDrops().add(stack);
        }
        EntityEquipment worn = dead.getEquipment();
        if (drops.equipmentFactor() <= 0 || worn == null) return;
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (EquipmentSlot slot : SLOTS) {
            ItemStack item = worn.getItem(slot);
            float chance = worn.getDropChance(slot);
            // 1 and above: picked up from a player, and dropped for certain.
            if (item.isEmpty() || chance <= 0 || chance >= 1 || random.nextDouble() >= (chance + 0.01 * looting) * drops.equipmentFactor()) continue;
            ItemStack copy = item.clone();
            int durability = copy.getType().getMaxDurability();
            if (durability > 0) copy.editMeta(Damageable.class, m -> m.setDamage((int) (durability * random.nextDouble(0.2, 0.95))));
            event.getDrops().add(copy);
        }
    }

    // --- golden apples -------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockDropItemEvent event) {
        String block = event.getBlockState().getType().getKey().toString();
        for (Item item : event.getItems()) gild(item, block);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDecay(LeavesDecayEvent event) {
        if (hardship.view().goldenApples() <= 0) return;
        Block b = event.getBlock();
        decay.set(new Decay(b.getWorld(), b.getX(), b.getY(), b.getZ(), b.getType(), b.getWorld().getGameTime()));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onItem(ItemSpawnEvent event) {
        Decay d = decay.get();
        if (d == null || event.getEntity().getItemStack().getType() != Material.APPLE) return;
        Location at = event.getLocation();
        if (at.getWorld().equals(d.world()) && at.getBlockX() == d.x() && at.getBlockY() == d.y() && at.getBlockZ() == d.z()
                && at.getWorld().getGameTime() == d.time()) gild(event.getEntity(), d.leaves().getKey().toString());
    }

    private void gild(Item item, String leaves) {
        ItemStack stack = item.getItemStack();
        if (stack.getType() != Material.APPLE || hardship.loot().goldenApples(leaves, stack.getAmount()) <= 0) return;
        item.setItemStack(ItemStack.of(Material.GOLDEN_APPLE, stack.getAmount()));
    }

    // --- weapons -------------------------------------------------------------------------------------

    private static WeaponAnvil.Slot slot(ItemStack item) {
        if (item == null || item.isEmpty()) return null;
        Map<String, Integer> enchantments = new HashMap<>();
        item.getEnchantments().forEach((e, level) -> enchantments.put(e.getKey().toString(), level));
        return new WeaponAnvil.Slot(PaperItems.marker(item), enchantments, item.getItemMeta() instanceof Damageable d ? d.getDamage() : 0,
                item.getType().getMaxDurability());
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onAnvil(PrepareAnvilEvent event) {
        ItemStack left = event.getInventory().getFirstItem(), right = event.getInventory().getSecondItem(), vanilla = event.getResult();
        String marker = PaperItems.marker(left);
        if (marker == null) return;
        WeaponAnvil.Result r = WeaponAnvil.combine(hardship.weapon(marker), slot(left), slot(right), slot(vanilla));
        if (r == null) return;
        if (r == WeaponAnvil.Result.NOTHING) {
            event.setResult(null);
            return;
        }
        ItemStack out = r.cost() > 0 ? left.clone() : vanilla.clone();
        out.removeEnchantments();
        r.enchantments().forEach((id, level) -> {
            Enchantment e = PaperItems.enchantment(id);
            if (e != null) out.addUnsafeEnchantment(e, level);
        });
        ItemMeta meta = out.getItemMeta();
        if (meta instanceof Damageable d) d.setDamage(r.damage());
        if (r.cost() > 0) {
            // Combining stays possible however often it was done.
            if (meta instanceof Repairable m) m.setRepairCost(Math.max(work(left), work(right)));
            String name = event.getView().getRenameText();
            if (name != null && !name.isBlank() && !name.equals(PlainTextComponentSerializer.plainText().serialize(left.effectiveName()))) {
                meta.displayName(Component.text(name));
            }
        }
        out.setItemMeta(meta);
        event.setResult(out);
        if (r.cost() > 0) event.getView().setRepairCost(r.cost());
    }

    private static int work(ItemStack item) { return item.getItemMeta() instanceof Repairable r ? r.getRepairCost() : 0; }

    /** An enchanting table does nothing for a locked weapon, not even after a grindstone. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTable(PrepareItemEnchantEvent event) {
        Weapon w = hardship.weapon(PaperItems.marker(event.getItem()));
        if (w != null && w.locked()) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTrident(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof Trident trident) || !(trident.getShooter() instanceof Player thrower)) return;
        ItemStack item = trident.getItemStack();
        Weapon w = hardship.weapon(PaperItems.marker(item));
        if (w == null || w.lightning() == null) return;
        Entity struck = event.getHitEntity();
        Location at = struck != null ? struck.getLocation() : event.getHitBlock() == null ? trident.getLocation()
                : (event.getHitBlockFace() == null ? event.getHitBlock() : event.getHitBlock().getRelative(event.getHitBlockFace())).getLocation().add(0.5, 0, 0.5);
        landing.set(new Landing(at, at.getWorld().getGameTime()));
        // The trident itself hurts whom it hit only after this event.
        PaperStorm storm = new PaperStorm(platform.plugin(), at.getWorld(), thrower, trident);
        storm.later(1, at.getX(), at.getY(), at.getZ(), () -> hardship.storm().landed(storm, thrower.getUniqueId(), w.lightning(),
                item.getEnchantmentLevel(Enchantment.CHANNELING), at.getX(), at.getY(), at.getZ(), struck == null ? null : struck.getUniqueId()));
    }

    /** Those tridents call their own lightning, not also the one of Channeling, which burns. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onLightning(LightningStrikeEvent event) {
        Landing l = landing.get();
        if (l == null || event.getCause() != LightningStrikeEvent.Cause.TRIDENT && event.getCause() != LightningStrikeEvent.Cause.ENCHANTMENT) return;
        Location at = event.getLightning().getLocation();
        if (at.getWorld().equals(l.at().getWorld()) && at.getWorld().getGameTime() == l.time() && at.distance(l.at()) < 6) event.setCancelled(true);
    }
}

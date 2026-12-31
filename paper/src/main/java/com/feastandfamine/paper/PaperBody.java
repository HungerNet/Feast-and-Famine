package com.feastandfamine.paper;

import com.feastandfamine.common.display.DisplayText;
import com.feastandfamine.common.hardship.Foe;
import com.feastandfamine.common.hardship.MobBody;
import com.feastandfamine.common.hardship.MobProfile;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Illusioner;
import org.bukkit.entity.Mob;
import org.bukkit.entity.PigZombie;
import org.bukkit.entity.Player;
import org.bukkit.entity.Raider;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** One of the mod's mobs on Paper. */
final class PaperBody implements MobBody {

    private static final double ARROW_SPEED = 1.6;

    private final PaperHardship platform;
    private final Mob mob;

    PaperBody(PaperHardship platform, Mob mob) {
        this.platform = platform;
        this.mob = mob;
    }

    Mob handle() { return mob; }

    // --- profile -------------------------------------------------------------------------------------

    /** Makes {@code mob} differ from its species. Before it enters the world. */
    static void apply(MobProfile p, Mob mob) {
        p.tags().forEach(mob::addScoreboardTag);
        base(mob, Attribute.MAX_HEALTH, p.health(), p.healthFactor());
        mob.setHealth(mob.getAttribute(Attribute.MAX_HEALTH).getValue());
        base(mob, Attribute.ATTACK_DAMAGE, p.damage(), p.damageFactor());
        base(mob, Attribute.MOVEMENT_SPEED, 0, p.speedFactor());
        base(mob, Attribute.SCALE, 0, p.scale());
        if (p.knockbackResistance() >= 0) base(mob, Attribute.KNOCKBACK_RESISTANCE, p.knockbackResistance(), 0);
        if (p.followRange() > 0) base(mob, Attribute.FOLLOW_RANGE, p.followRange(), 0);
        if (!p.name().isEmpty()) {
            mob.customName(PaperMessages.text(DisplayText.colorize(p.name())).replaceText(b -> b.matchLiteral("{mob}")
                    .replacement(Component.translatable(mob.getType().translationKey()))));
            mob.setCustomNameVisible(p.stays());
        }
        if (p.fireproof()) mob.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, PotionEffect.INFINITE_DURATION, 0, false, false));
        if (p.stays()) {
            mob.setRemoveWhenFarAway(false);
            mob.setCanPickupItems(false);
            if (mob instanceof Ageable a) a.setAdult();
        }
        for (Map.Entry<String, com.feastandfamine.common.config.ItemSpec> e : p.equipment().entrySet()) {
            EquipmentSlot slot = switch (e.getKey()) {
                case "mainhand" -> EquipmentSlot.HAND;
                case "offhand" -> EquipmentSlot.OFF_HAND;
                default -> EquipmentSlot.valueOf(e.getKey().toUpperCase(java.util.Locale.ROOT));
            };
            mob.getEquipment().setItem(slot, PaperItems.create(e.getValue()), true);
            mob.getEquipment().setDropChance(slot, 0f);
        }
        if (mob instanceof Raider r) {
            r.setPatrolLeader(false);
            r.setCanJoinRaid(false);
        }
        if (p.glow() != null) mob.setGlowing(true);
    }

    private static void base(Mob mob, Attribute attribute, double value, double factor) {
        AttributeInstance a = mob.getAttribute(attribute);
        if (a == null) return;
        double wanted = value > 0 || factor == 0 ? value : a.getBaseValue() * factor;
        if (wanted != a.getBaseValue()) a.setBaseValue(wanted);
    }

    // --- body ----------------------------------------------------------------------------------------

    @Override public UUID id() { return mob.getUniqueId(); }
    @Override public String mob() { return mob.getType().getKey().toString(); }
    @Override public String world() { return mob.getWorld().getKey().toString(); }
    @Override public double x() { return mob.getX(); }
    @Override public double y() { return mob.getY(); }
    @Override public double z() { return mob.getZ(); }
    @Override public boolean gone() { return !mob.isValid(); }
    @Override public double health() { return mob.getHealth(); }
    @Override public double maxHealth() { return mob.getAttribute(Attribute.MAX_HEALTH).getValue(); }
    @Override public boolean inWater() { return mob.isInWater(); }
    @Override public boolean onGround() { return mob.isOnGround(); }
    @Override public boolean hasTarget() { return mob.getTarget() != null; }
    @Override public void leaveVehicle() { if (mob.isInsideVehicle()) mob.leaveVehicle(); }
    @Override public void push(double x, double y, double z) { mob.setVelocity(new Vector(x, y, z)); }

    @Override
    public void heal(double amount) {
        if (!mob.isDead()) mob.setHealth(Math.min(maxHealth(), mob.getHealth() + amount));
    }

    @Override
    public List<Foe> foes(double range) {
        List<Player> near = new ArrayList<>();
        Location at = mob.getLocation();
        for (Player p : mob.getWorld().getPlayers()) {
            GameMode mode = p.getGameMode();
            if ((mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE) && Bukkit.isOwnedByCurrentRegion(p) && !p.isDead()
                    && p.getLocation().distanceSquared(at) <= range * range) near.add(p);
        }
        near.sort(Comparator.comparingDouble(p -> p.getLocation().distanceSquared(at)));
        List<Foe> out = new ArrayList<>();
        for (Player p : near) out.add(new PaperFoe(p));
        return out;
    }

    private static Player player(Foe foe) { return ((PaperFoe) foe).player(); }

    @Override public boolean sees(Foe foe) { return mob.hasLineOfSight(player(foe)); }

    @Override
    public void attack(Foe foe) {
        Player target = player(foe);
        if (target.equals(mob.getTarget())) return;
        if (mob instanceof PigZombie z) z.setAngry(true);
        mob.setTarget(target);
        // Some species, such as the breeze, remember their target elsewhere: walk it to where it notices them.
        if (!target.equals(mob.getTarget())) mob.getPathfinder().moveTo(target);
    }

    /** The place at (x, y, z) or up to three blocks above or below where {@code entity} can stand, or null. */
    static Location standing(Entity entity, double x, double y, double z) {
        World world = entity.getWorld();
        Location to = new Location(world, x, y, z, entity.getYaw(), entity.getPitch());
        if (!world.isChunkLoaded(to.getBlockX() >> 4, to.getBlockZ() >> 4) || !Bukkit.isOwnedByCurrentRegion(to)) return null;
        for (int i : new int[] {0, 1, -1, 2, -2, 3, -3}) {
            double at = i == 0 ? y : Math.floor(y) + i;
            if (at < world.getMinHeight() + 1 || !world.getBlockAt(to.getBlockX(), (int) Math.floor(at - 0.01), to.getBlockZ()).isSolid()
                    && !world.getBlockAt(to.getBlockX(), (int) Math.floor(at), to.getBlockZ()).isLiquid()) continue;
            BoundingBox box = entity.getBoundingBox().shift(x - entity.getX(), at - entity.getY(), z - entity.getZ());
            if (entity.wouldCollideUsing(box)) continue;
            to.setY(at);
            return to;
        }
        return null;
    }

    @Override
    public boolean teleport(double x, double y, double z) {
        Location to = standing(mob, x, y, z);
        if (to == null) return false;
        if (platform.folia()) mob.teleportAsync(to);
        else return mob.teleport(to);
        return true;
    }

    @Override
    public void shoot(Foe foe, double sideways) {
        Player target = player(foe);
        Location from = mob.getEyeLocation().subtract(0, 0.1, 0);
        double dx = target.getX() - from.getX(), dz = target.getZ() - from.getZ();
        // As skeletons aim: a little higher the farther away the target is.
        Vector v = new Vector(dx, target.getY() + target.getHeight() / 3 - from.getY() + Math.hypot(dx, dz) * 0.2, dz)
                .normalize().multiply(ARROW_SPEED).rotateAroundY(Math.toRadians(sideways));
        mob.launchProjectile(Arrow.class, v, a -> a.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED));
    }

    @Override
    public void invisible(int ticks) {
        // Players would see images of it instead, also inside walls.
        if (mob instanceof Illusioner) return;
        mob.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, ticks, 0, false, false));
        if (!mob.isGlowing()) return;
        mob.setGlowing(false);
        mob.getScheduler().runDelayed(platform.plugin(), t -> mob.setGlowing(true), null, ticks);
    }

    @Override
    public void sound(String id, double volume, double pitch) {
        mob.getWorld().playSound(mob.getLocation(), id, SoundCategory.HOSTILE, (float) volume, (float) pitch);
    }

    @Override
    public void particles(String id, double x, double y, double z, int count, double spread) {
        NamespacedKey key = NamespacedKey.fromString(id);
        Particle type = key == null ? null : RegistryAccess.registryAccess().getRegistry(RegistryKey.PARTICLE_TYPE).get(key);
        if (type != null && type.getDataType() == Void.class) mob.getWorld().spawnParticle(type, x, y, z, count, spread, spread, spread, 0.02);
    }

    @Override
    public MobBody copy(MobProfile profile) {
        for (int i = 0; i < 24; i++) {
            double angle = Math.random() * Math.PI * 2, r = 2 + Math.random() * 3;
            Location at = standing(mob, x() + Math.cos(angle) * r, y(), z() + Math.sin(angle) * r);
            // One it cannot see would be out of everyone's reach, and it could end up there itself.
            if (at != null && mob.hasLineOfSight(at.clone().add(0, mob.getEyeHeight(), 0))) return platform.spawn(at, mob.getType(), profile);
        }
        return null;
    }

    @Override
    public void drop(List<com.feastandfamine.common.config.ItemSpec> items) {
        for (var item : items) {
            ItemStack stack = PaperItems.create(item);
            if (!stack.isEmpty()) mob.getWorld().dropItemNaturally(mob.getLocation(), stack);
        }
    }

    @Override public boolean hasTotem() { return mob.getEquipment().getItemInOffHand().getType() == Material.TOTEM_OF_UNDYING; }

    @Override
    public void giveTotem() {
        mob.getEquipment().setItemInOffHand(ItemStack.of(Material.TOTEM_OF_UNDYING), true);
        mob.getEquipment().setItemInOffHandDropChance(0f);
    }

    @Override
    public void remove() {
        if (Bukkit.isOwnedByCurrentRegion(mob)) mob.remove();
        else mob.getScheduler().run(platform.plugin(), t -> mob.remove(), null);
    }

    @Override
    public void every(int ticks, BooleanSupplier task) {
        mob.getScheduler().runAtFixedRate(platform.plugin(), t -> {
            if (!task.getAsBoolean()) t.cancel();
        }, null, ticks, ticks);
    }
}

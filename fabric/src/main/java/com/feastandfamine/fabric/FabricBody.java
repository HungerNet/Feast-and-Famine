package com.feastandfamine.fabric;

import com.feastandfamine.common.config.ItemSpec;
import com.feastandfamine.common.hardship.Foe;
import com.feastandfamine.common.hardship.MobBody;
import com.feastandfamine.common.hardship.MobProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.monster.PatrollingMonster;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** One of the mod's mobs on Fabric. Server thread only. */
final class FabricBody implements MobBody {

    private static final float ARROW_SPEED = 1.6f;

    private final FabricHardship platform;
    private final Mob mob;

    FabricBody(FabricHardship platform, Mob mob) {
        this.platform = platform;
        this.mob = mob;
    }

    Mob handle() { return mob; }

    // --- profile -------------------------------------------------------------------------------------

    /** Makes {@code mob} differ from its species. Before it enters the world. */
    static void apply(MinecraftServer server, MobProfile p, Mob mob) {
        p.tags().forEach(mob::addTag);
        base(mob, Attributes.MAX_HEALTH, p.health(), p.healthFactor());
        mob.setHealth(mob.getMaxHealth());
        base(mob, Attributes.ATTACK_DAMAGE, p.damage(), p.damageFactor());
        base(mob, Attributes.MOVEMENT_SPEED, 0, p.speedFactor());
        base(mob, Attributes.SCALE, 0, p.scale());
        if (p.knockbackResistance() >= 0) base(mob, Attributes.KNOCKBACK_RESISTANCE, p.knockbackResistance(), 0);
        if (p.followRange() > 0) base(mob, Attributes.FOLLOW_RANGE, p.followRange(), 0);
        if (!p.name().isEmpty()) {
            mob.setCustomName(FabricText.of(p.name(), Style.EMPTY, mob.getType().getDescription()));
            mob.setCustomNameVisible(p.stays());
        }
        if (p.fireproof()) mob.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, MobEffectInstance.INFINITE_DURATION, 0, false, false));
        if (p.stays()) {
            mob.setPersistenceRequired();
            mob.setCanPickUpLoot(false);
            mob.setBaby(false);
        }
        for (Map.Entry<String, ItemSpec> e : p.equipment().entrySet()) {
            EquipmentSlot slot = EquipmentSlot.byName(e.getKey());
            mob.setItemSlot(slot, FabricItems.create(server, e.getValue()));
            mob.setDropChance(slot, 0f);
        }
        if (mob instanceof PatrollingMonster m) m.setPatrolLeader(false);
        if (mob instanceof Raider r) r.setCanJoinRaid(false);
        if (p.glow() != null) mob.setGlowingTag(true);
    }

    private static void base(Mob mob, Holder<Attribute> attribute, double value, double factor) {
        AttributeInstance a = mob.getAttribute(attribute);
        if (a == null) return;
        double wanted = value > 0 || factor == 0 ? value : a.getBaseValue() * factor;
        if (wanted != a.getBaseValue()) a.setBaseValue(wanted);
    }

    // --- body ----------------------------------------------------------------------------------------

    private ServerLevel level() { return (ServerLevel) mob.level(); }

    @Override public UUID id() { return mob.getUUID(); }
    @Override public String mob() { return EntityType.getKey(mob.getType()).toString(); }
    @Override public String world() { return FabricCompat.dimension(mob.level()); }
    @Override public double x() { return mob.getX(); }
    @Override public double y() { return mob.getY(); }
    @Override public double z() { return mob.getZ(); }
    @Override public boolean gone() { return mob.isRemoved() || mob.isDeadOrDying(); }
    @Override public double health() { return mob.getHealth(); }
    @Override public double maxHealth() { return mob.getMaxHealth(); }
    @Override public void heal(double amount) { mob.heal((float) amount); }
    @Override public boolean inWater() { return mob.isInWater(); }
    @Override public boolean onGround() { return mob.onGround(); }
    @Override public boolean hasTarget() { return mob.getTarget() != null; }
    @Override public void leaveVehicle() { mob.stopRiding(); }
    @Override public void push(double x, double y, double z) { mob.setDeltaMovement(x, y, z); }

    @Override
    public List<Foe> foes(double range) {
        List<ServerPlayer> near = new ArrayList<>();
        for (ServerPlayer p : level().players()) {
            if (FabricHardship.playing(p) && p.distanceToSqr(mob) <= range * range) near.add(p);
        }
        near.sort(Comparator.comparingDouble(p -> p.distanceToSqr(mob)));
        List<Foe> out = new ArrayList<>();
        for (ServerPlayer p : near) out.add(new FabricFoe(p));
        return out;
    }

    private static ServerPlayer player(Foe foe) { return ((FabricFoe) foe).player(); }

    @Override public boolean sees(Foe foe) { return mob.hasLineOfSight(player(foe)); }

    @Override
    public void attack(Foe foe) {
        ServerPlayer target = player(foe);
        if (target == mob.getTarget()) return;
        if (mob instanceof NeutralMob n) n.startPersistentAngerTimer();
        mob.setTarget(target);
        // Some species, such as the breeze, remember their target elsewhere.
        if (mob.getTarget() != target) mob.getBrain().setMemory(MemoryModuleType.ATTACK_TARGET, target);
    }

    /** Whether no block is between two places. */
    static boolean clear(ServerLevel level, Vec3 from, Vec3 to, Entity by) {
        return level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, by)).getType() == HitResult.Type.MISS;
    }

    static boolean solid(ServerLevel level, BlockPos pos) { return !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty(); }

    /** The place at (x, y, z) or up to three blocks above or below where {@code entity} can stand, or null. */
    static Vec3 standing(Entity entity, double x, double y, double z) {
        ServerLevel level = (ServerLevel) entity.level();
        if (!level.isLoaded(BlockPos.containing(x, y, z))) return null;
        for (int i : new int[] {0, 1, -1, 2, -2, 3, -3}) {
            double at = i == 0 ? y : Math.floor(y) + i;
            if (!solid(level, BlockPos.containing(x, at - 0.01, z)) && level.getFluidState(BlockPos.containing(x, at, z)).isEmpty()) continue;
            AABB box = entity.getBoundingBox().move(x - entity.getX(), at - entity.getY(), z - entity.getZ());
            if (level.noCollision(entity, box)) return new Vec3(x, at, z);
        }
        return null;
    }

    @Override
    public boolean teleport(double x, double y, double z) {
        Vec3 to = standing(mob, x, y, z);
        if (to == null) return false;
        mob.teleportTo(to.x, to.y, to.z);
        return true;
    }

    @Override
    public void shoot(Foe foe, double sideways) {
        ServerPlayer target = player(foe);
        Projectile arrow = FabricCompat.arrow(level(), mob);
        double dx = target.getX() - mob.getX(), dz = target.getZ() - mob.getZ();
        // As skeletons aim: a little higher the farther away the target is.
        double dy = target.getY(1.0 / 3) - arrow.getY() + Math.hypot(dx, dz) * 0.2;
        double a = Math.toRadians(sideways), sin = Math.sin(a), cos = Math.cos(a);
        arrow.shoot(dx * cos + dz * sin, dy, dz * cos - dx * sin, ARROW_SPEED, 0);
        level().addFreshEntity(arrow);
    }

    @Override
    public void invisible(int ticks) {
        // Players would see images of it instead, also inside walls.
        if (EntityType.getKey(mob.getType()).toString().equals("minecraft:illusioner")) return;
        mob.addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, ticks, 0, false, false));
        if (!mob.hasGlowingTag()) return;
        mob.setGlowingTag(false);
        every(ticks, () -> {
            mob.setGlowingTag(true);
            return false;
        });
    }

    @Override
    public void sound(String id, double volume, double pitch) {
        Holder<SoundEvent> sound = FabricCompat.sound(id);
        if (sound != null) level().playSound(null, x(), y(), z(), sound, SoundSource.HOSTILE, (float) volume, (float) pitch);
    }

    @Override
    public void particles(String id, double x, double y, double z, int count, double spread) {
        if (FabricCompat.find(BuiltInRegistries.PARTICLE_TYPE, id).orElse(null) instanceof SimpleParticleType type) {
            level().sendParticles(type, x, y, z, count, spread, spread, spread, 0.02);
        }
    }

    @Override
    public MobBody copy(MobProfile profile) {
        for (int i = 0; i < 24; i++) {
            double angle = Math.random() * Math.PI * 2, r = 2 + Math.random() * 3;
            Vec3 at = standing(mob, x() + Math.cos(angle) * r, y(), z() + Math.sin(angle) * r);
            // One it cannot see would be out of everyone's reach, and it could end up there itself.
            if (at != null && clear(level(), mob.getEyePosition(), at.add(0, mob.getEyeHeight(), 0), mob)) return platform.spawn(level(), at, mob.getType(), profile);
        }
        return null;
    }

    @Override
    public void drop(List<ItemSpec> items) {
        platform.drop(mob, items);
    }

    @Override public boolean hasTotem() { return mob.getItemBySlot(EquipmentSlot.OFFHAND).getItem() == Items.TOTEM_OF_UNDYING; }

    @Override
    public void giveTotem() {
        mob.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.TOTEM_OF_UNDYING));
        mob.setDropChance(EquipmentSlot.OFFHAND, 0f);
    }

    @Override public void remove() { mob.discard(); }
    @Override public void every(int ticks, BooleanSupplier task) { platform.every(mob, ticks, task); }
}

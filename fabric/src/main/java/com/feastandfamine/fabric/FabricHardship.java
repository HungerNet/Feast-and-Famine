package com.feastandfamine.fabric;

import com.feastandfamine.common.config.HardshipConfig;
import com.feastandfamine.common.config.ItemSpec;
import com.feastandfamine.common.hardship.Hardship;
import com.feastandfamine.common.hardship.HardshipPlatform;
import com.feastandfamine.common.hardship.LootDirector;
import com.feastandfamine.common.hardship.MobBody;
import com.feastandfamine.common.hardship.MobProfile;
import com.feastandfamine.common.hardship.SpawnDirector;
import com.feastandfamine.common.hardship.Tags;
import com.feastandfamine.common.hardship.WeaponAnvil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.food.FoodData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.IntStream;

/** What hardship needs from Fabric, and what the mixins report to it. Server thread only. */
public final class FabricHardship implements HardshipPlatform {

    private static final EquipmentSlot[] SLOTS = {EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND, EquipmentSlot.HEAD, EquipmentSlot.CHEST,
            EquipmentSlot.LEGS, EquipmentSlot.FEET};

    private static final class Task {
        /** It stops when this one is gone; null: nothing. */
        final Mob mob;
        final int ticks;
        final BooleanSupplier run;
        int left;

        Task(Mob mob, int ticks, BooleanSupplier run) {
            this.mob = mob;
            this.ticks = left = Math.max(1, ticks);
            this.run = run;
        }
    }

    private final MinecraftServer server;
    private final Map<String, Boolean> mobs = new HashMap<>();
    private final List<Task> tasks = new ArrayList<>(), added = new ArrayList<>();
    private Hardship hardship;

    FabricHardship(MinecraftServer server) {
        this.server = server;
    }

    /** Also finds the mobs that were loaded before the mod started. */
    void start(Hardship hardship) {
        this.hardship = hardship;
        for (ServerLevel level : server.getAllLevels()) {
            List<Entity> all = new ArrayList<>();
            level.getAllEntities().forEach(all::add);
            all.forEach(this::loaded);
        }
    }

    // --- scheduling ----------------------------------------------------------------------------------

    void tick() {
        tasks.addAll(added);
        added.clear();
        tasks.removeIf(t -> t.mob != null && t.mob.isRemoved() || --t.left <= 0 && !again(t));
    }

    private static boolean again(Task t) {
        t.left = t.ticks;
        return t.run.getAsBoolean();
    }

    void every(Mob mob, int ticks, BooleanSupplier task) { added.add(new Task(mob, ticks, task)); }

    void later(int ticks, Runnable task) {
        added.add(new Task(null, ticks, () -> {
            task.run();
            return false;
        }));
    }

    @Override
    public void runGlobal(Runnable task) {
        if (server.isSameThread()) task.run();
        else server.execute(task);
    }

    // --- players -------------------------------------------------------------------------------------

    static boolean playing(ServerPlayer p) { return p.isAlive() && !p.isSpectator() && !p.isCreative(); }

    @Override
    public List<Spot> players() {
        List<Spot> out = new ArrayList<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            out.add(new Spot(p.getUUID(), p.getName().getString(), FabricCompat.dimension(p.level()), p.getX(), p.getY(), p.getZ(),
                    p.getYRot(), p.getXRot(), playing(p)));
        }
        return out;
    }

    @Override
    public void give(UUID player, List<ItemSpec> items, Consumer<List<Integer>> undelivered) {
        ServerPlayer p = server.getPlayerList().getPlayer(player);
        if (p == null || !p.isAlive()) {
            undelivered.accept(IntStream.range(0, items.size()).boxed().toList());
            return;
        }
        List<Integer> left = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            ItemStack stack = FabricItems.create(server, items.get(i));
            if (stack.isEmpty()) continue;
            int amount = stack.getCount();
            p.getInventory().add(stack);
            if (stack.getCount() == amount) left.add(i);
            else if (!stack.isEmpty()) Block.popResource(p.level(), p.blockPosition(), stack); // half of it fit
        }
        undelivered.accept(left);
    }

    @Override
    public void feed(UUID player, int food, double saturation) {
        ServerPlayer p = server.getPlayerList().getPlayer(player);
        if (p == null || !p.isAlive()) return;
        // Set directly, which no state scales.
        FoodData data = p.getFoodData();
        int level = Math.max(data.getFoodLevel(), Math.min(20, data.getFoodLevel() + food));
        data.setFoodLevel(level);
        data.setSaturation(Math.max(data.getSaturationLevel(), (float) Math.min(level, data.getSaturationLevel() + saturation)));
    }

    /** Before what it ate counts. */
    public void eats(ServerPlayer player, ItemStack item) {
        String marker = FabricItems.marker(item);
        if (marker != null) hardship.eats(player.getUUID(), marker);
    }

    // --- what this Minecraft has ---------------------------------------------------------------------

    @Override
    public boolean known(Kind kind, String id) {
        return switch (kind) {
            case MOB -> mobs.computeIfAbsent(id, i -> type(i) != null);
            case ITEM -> FabricItems.known(id);
            case ENCHANTMENT -> FabricItems.enchantment(server, id).isPresent();
            case EFFECT -> FabricCompat.mobEffect(id).isPresent();
            case BLOCK -> FabricCompat.find(BuiltInRegistries.BLOCK, id).isPresent();
        };
    }

    /** Only the entity itself tells whether it is a mob. */
    private EntityType<?> type(String id) {
        EntityType<?> type = FabricCompat.find(BuiltInRegistries.ENTITY_TYPE, id).orElse(null);
        if (type == null) return null;
        return FabricCompat.create(type, server.overworld()) instanceof Mob ? type : null;
    }

    // --- placing mobs --------------------------------------------------------------------------------

    @Override
    public void place(UUID player, String mob, MobProfile profile, double min, double max, Consumer<MobBody> result) {
        EntityType<?> type = type(mob);
        ServerPlayer near = player == null ? null : server.getPlayerList().getPlayer(player);
        if (type == null || player != null && near == null) result.accept(null);
        else if (near != null) result.accept(placeAround((ServerLevel) near.level(), near.position(), false, type, profile, min, max));
        else result.accept(placeAround(FabricCompat.spawnLevel(server), Vec3.atBottomCenterOf(FabricCompat.spawnPos(server)), true, type, profile, min, max));
    }

    /** @param surface on top of the terrain, whose chunks are loaded if need be */
    private MobBody placeAround(ServerLevel level, Vec3 center, boolean surface, EntityType<?> type, MobProfile profile, double min, double max) {
        if (level.getDifficulty() == Difficulty.PEACEFUL) return null;
        ThreadLocalRandom random = ThreadLocalRandom.current();
        // First dry land, then anything one can stand or swim in.
        for (int i = 0; i < 48; i++) {
            double angle = random.nextDouble(Math.PI * 2), r = random.nextDouble(min, max + 0.01);
            BlockPos at = BlockPos.containing(center.x + Math.cos(angle) * r, center.y, center.z + Math.sin(angle) * r);
            if (surface) level.getChunk(at.getX() >> 4, at.getZ() >> 4);
            else if (!level.isLoaded(at)) continue;
            int from = surface ? level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, at.getX(), at.getZ()) : at.getY() + 5;
            for (int y = from; y > from - (surface ? 1 : 10); y--) {
                BlockPos pos = at.atY(y);
                if (!ground(level, pos.below(), i >= 24) || FabricBody.solid(level, pos) || FabricBody.solid(level, pos.above())
                        || FabricBody.solid(level, pos.above(2))) continue;
                return spawn(level, Vec3.atBottomCenterOf(pos), type, profile);
            }
        }
        return null;
    }

    private static boolean ground(ServerLevel level, BlockPos pos, boolean water) {
        Block block = level.getBlockState(pos).getBlock();
        return FabricBody.solid(level, pos) && block != Blocks.MAGMA_BLOCK && block != Blocks.CACTUS || water && level.getFluidState(pos).is(FluidTags.WATER);
    }

    /** One of the mod's own: nothing about it is random. Null if something prevents it. */
    MobBody spawn(ServerLevel level, Vec3 at, EntityType<?> type, MobProfile profile) {
        if (!(FabricCompat.create(type, level) instanceof Mob mob)) return null;
        FabricCompat.moveTo(mob, at.x, at.y, at.z, ThreadLocalRandom.current().nextFloat(360));
        FabricBody.apply(server, profile, mob);
        if (!level.addFreshEntity(mob)) return null;
        if (profile.glow() != null) color(mob, profile.glow());
        return new FabricBody(this, mob);
    }

    /** The color of an outline comes from the mob's team. */
    private void color(Mob mob, String color) {
        Scoreboard board = server.getScoreboard();
        PlayerTeam team = board.getPlayerTeam("faf_" + color);
        if (team == null) team = board.addPlayerTeam("faf_" + color);
        FabricCompat.teamColor(team, color);
        board.addPlayerToTeam(mob.getScoreboardName(), team);
    }

    void drop(LivingEntity from, List<ItemSpec> items) {
        for (ItemSpec item : items) {
            ItemStack stack = FabricItems.create(server, item);
            if (!stack.isEmpty()) Block.popResource(from.level(), from.blockPosition(), stack);
        }
    }

    // --- world ---------------------------------------------------------------------------------------

    @Override
    public Place spawn() {
        BlockPos p = FabricCompat.spawnPos(server);
        return new Place(FabricCompat.dimension(FabricCompat.spawnLevel(server)), p.getX(), p.getY(), p.getZ());
    }

    @Override public long time() { return FabricCompat.time(server); }

    @Override
    public void time(long total, boolean now) {
        long current = time();
        if (current != total && (now || Math.abs(current - total) >= 20)) FabricCompat.time(server, total);
    }

    @Override public double tickMillis() { return server.getAverageTickTimeNanos() / 1e6; }

    // --- from the mixins -----------------------------------------------------------------------------

    /** What takes the place of a natural spawn: usually the same mob. */
    public Entity spawning(Entity entity) {
        if (!(entity instanceof Mob mob) || !(mob instanceof Enemy) || !(mob.level() instanceof ServerLevel level) || Tags.ours(FabricCompat.tags(mob))) return entity;
        SpawnDirector.Decision d = hardship.spawns().decide(new SpawnDirector.Spawn(EntityType.getKey(mob.getType()).toString(),
                FabricCompat.dimension(level), mob.getX(), mob.getY(), mob.getZ(), !level.getFluidState(mob.blockPosition()).isEmpty()));
        if (d.keep()) return entity;
        if (d.mob() != null) {
            EntityType<?> type = type(d.mob());
            Mob other = type == null ? null : natural(level, mob, type);
            if (other == null) return entity;
            FabricBody.apply(server, d.profile(), other);
            mob.stopRiding();
            mob.ejectPassengers();
            return other;
        }
        if (d.profile() != null) {
            FabricBody.apply(server, d.profile(), mob);
            hardship.spawns().arrived(d, new FabricBody(this, mob));
        }
        if (d.extra()) {
            Mob extra = natural(level, mob, mob.getType());
            if (extra != null) level.addFreshEntityWithPassengers(extra);
        }
        return entity;
    }

    private static Mob natural(ServerLevel level, Mob at, EntityType<?> type) {
        if (!(FabricCompat.create(type, level) instanceof Mob mob)) return null;
        FabricCompat.moveTo(mob, at.getX(), at.getY(), at.getZ(), at.getYRot());
        FabricCompat.finalizeSpawn(mob, level);
        return mob;
    }

    /** A mob has been read from the world's files. */
    public void loaded(Entity entity) {
        if (!(entity instanceof Mob mob)) return;
        Set<String> tags = FabricCompat.tags(mob);
        if (!Tags.ours(tags)) return;
        hardship.loaded(new FabricBody(this, mob), Set.copyOf(tags));
        String id = Tags.championId(tags);
        HardshipConfig.Champion c = id == null ? null : hardship.view().config().champions().get(id);
        if (c != null && !mob.isRemoved()) color(mob, c.color().glow);
    }

    /** @return the damage that counts, before armour */
    public float hurt(LivingEntity victim, DamageSource source, float amount) {
        Entity cause = source.getEntity();
        if (victim instanceof ServerPlayer player) {
            if (!(cause instanceof Mob mob) || !Tags.ours(FabricCompat.tags(mob))) return amount;
            return (float) hardship.playerHurt(mob.getUUID(), EntityType.getKey(mob.getType()).toString(), FabricCompat.tags(mob),
                    source.getDirectEntity() instanceof Projectile, new FabricFoe(player), amount);
        }
        if (!(victim instanceof Mob mob) || !Tags.ours(FabricCompat.tags(mob)) || source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) return amount;
        FabricFoe by = cause instanceof ServerPlayer p ? new FabricFoe(p) : null;
        double counts = hardship.mobHurt(mob.getUUID(), FabricCompat.tags(mob), by, by != null && source.getDirectEntity() == cause, amount);
        if (counts >= 0) return (float) counts;
        FabricBody copy = new FabricBody(this, mob);
        copy.sound("minecraft:block.glass.break", 0.8, 1.3);
        copy.particles("minecraft:poof", copy.x(), copy.y() + 1, copy.z(), 16, 0.4);
        copy.remove();
        return 0;
    }

    /** Whether it leaves nothing behind. */
    public static boolean worthless(LivingEntity dead) { return FabricCompat.tags(dead).contains(Tags.DECOY); }

    /** Its usual loot has been dropped. */
    public void died(LivingEntity dead) {
        if (dead instanceof ServerPlayer player) hardship.playerDied(player.getUUID());
        Set<String> tags = Set.copyOf(FabricCompat.tags(dead));
        if (!(dead instanceof Enemy) && !Tags.ours(tags)) return;
        ServerPlayer killer = dead.getKillCredit() instanceof ServerPlayer p ? p : null;
        int looting = killer == null ? 0 : FabricItems.enchantment(server, "minecraft:looting")
                .map(e -> EnchantmentHelper.getItemEnchantmentLevel(e, killer.getMainHandItem())).orElse(0);
        LootDirector.Drops drops = hardship.died(new LootDirector.Death(dead.getUUID(), EntityType.getKey(dead.getType()).toString(),
                FabricCompat.dimension(dead.level()), dead.getX(), dead.getY(), dead.getZ(), killer == null ? null : killer.getUUID(),
                killer == null ? null : killer.getName().getString(), looting, tags));
        drop(dead, drops.items());
        if (drops.equipmentFactor() <= 0 || !(dead instanceof Mob mob)) return;
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (EquipmentSlot slot : SLOTS) {
            ItemStack item = mob.getItemBySlot(slot);
            float chance = FabricCompat.dropChance(mob, slot);
            // 1 and above: picked up from a player, and dropped for certain.
            if (item.isEmpty() || chance <= 0 || chance >= 1 || random.nextDouble() >= (chance + 0.01 * looting) * drops.equipmentFactor()) continue;
            ItemStack copy = item.copy();
            FabricItems.wear(copy, 0.2, 0.95);
            Block.popResource(mob.level(), mob.blockPosition(), copy);
        }
    }

    /** Apples from leaves may be golden. */
    public List<ItemStack> blockDrops(BlockState state, List<ItemStack> drops) {
        if (!(state.getBlock() instanceof LeavesBlock) || drops.isEmpty() || hardship.view().goldenApples() <= 0) return drops;
        List<ItemStack> out = new ArrayList<>(drops);
        out.replaceAll(s -> s.getItem() == Items.APPLE && hardship.loot().goldenApples(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(), s.getCount()) > 0
                ? new ItemStack(Items.GOLDEN_APPLE, s.getCount()) : s);
        return out;
    }

    // --- weapons -------------------------------------------------------------------------------------

    private static HardshipConfig.Weapon weapon(ItemStack item) {
        FabricHardship h = FeastAndFamineFabric.hardship();
        return h == null || h.hardship == null || item.isEmpty() ? null : h.hardship.weapon(FabricItems.marker(item));
    }

    /** Whether Illusioners stay visible. */
    public static boolean noMirrors() {
        FabricHardship h = FeastAndFamineFabric.hardship();
        return h != null && h.hardship != null && h.hardship.view().config().hardship().enabled();
    }

    public static boolean locked(ItemStack item) {
        HardshipConfig.Weapon w = weapon(item);
        return w != null && w.locked();
    }

    public static boolean callsLightning(ItemStack item) {
        HardshipConfig.Weapon w = weapon(item);
        return w != null && w.lightning() != null;
    }

    private int channeling(ItemStack item) {
        return FabricItems.enchantment(server, "minecraft:channeling").map(e -> EnchantmentHelper.getItemEnchantmentLevel(e, item)).orElse(0);
    }

    /** A projectile has hit something, or, as Minecraft tells it on every tick of its flight, nothing. */
    public void landed(Projectile projectile, HitResult hit) {
        if (hit.getType() == HitResult.Type.MISS || hardship == null || !(projectile.level() instanceof ServerLevel level) || !(projectile.getOwner() instanceof ServerPlayer thrower)
                || !EntityType.getKey(projectile.getType()).toString().equals("minecraft:trident")) return;
        ItemStack item = projectile.getWeaponItem();
        HardshipConfig.Weapon w = item == null ? null : weapon(item);
        if (w == null || w.lightning() == null) return;
        Entity struck = hit instanceof EntityHitResult e ? e.getEntity() : null;
        Vec3 at = struck != null ? struck.position()
                : hit instanceof BlockHitResult b ? Vec3.atBottomCenterOf(b.getBlockPos().relative(b.getDirection())) : hit.getLocation();
        hardship.storm().landed(new FabricStorm(this, level, thrower, projectile), thrower.getUUID(), w.lightning(), channeling(item), at.x, at.y, at.z,
                struck == null ? null : struck.getUUID());
    }

    private double lures(ServerPlayer p) {
        ItemStack main = p.getMainHandItem(), off = p.getOffhandItem();
        return Math.max(hardship.lures(FabricItems.marker(main), channeling(main)), hardship.lures(FabricItems.marker(off), channeling(off)));
    }

    @Override
    public void lure() {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            double range = playing(p) ? lures(p) : 0;
            if (range <= 0) continue;
            for (Creeper c : p.level().getEntitiesOfClass(Creeper.class, p.getBoundingBox().inflate(range),
                    c -> c.isAlive() && c.getTarget() == null && c.distanceTo(p) <= range && c.hasLineOfSight(p))) {
                c.setTarget(p);
                every(c, 20, () -> {
                    if (c.getTarget() != p) return false;
                    if (lures(p) >= c.distanceTo(p)) return true;
                    if (c.distanceTo(p) > c.getAttributeValue(Attributes.FOLLOW_RANGE)) c.setTarget(null);
                    return false;
                });
            }
        }
    }

    private WeaponAnvil.Slot slot(ItemStack item) {
        if (item.isEmpty()) return null;
        Map<String, Integer> enchantments = new HashMap<>();
        for (Holder<Enchantment> e : item.getEnchantments().keySet()) enchantments.put(e.getRegisteredName(), item.getEnchantments().getLevel(e));
        return new WeaponAnvil.Slot(FabricItems.marker(item), enchantments, item.getDamageValue(), item.getMaxDamage());
    }

    /** @return what it costs, or 0 for what Minecraft asks for */
    public static int anvil(AbstractContainerMenu menu, String name) {
        FabricHardship h = FeastAndFamineFabric.hardship();
        ItemStack left = menu.getSlot(0).getItem(), right = menu.getSlot(1).getItem(), vanilla = menu.getSlot(2).getItem();
        if (h == null || left.isEmpty() || FabricItems.marker(left) == null) return 0;
        WeaponAnvil.Result r = WeaponAnvil.combine(weapon(left), h.slot(left), h.slot(right), h.slot(vanilla));
        if (r == null) return 0;
        ItemStack out = r == WeaponAnvil.Result.NOTHING ? ItemStack.EMPTY : r.cost() > 0 ? left.copy() : vanilla;
        if (!out.isEmpty()) {
            EnchantmentHelper.updateEnchantments(out, all -> {
                all.removeIf(e -> true);
                r.enchantments().forEach((id, level) -> FabricItems.enchantment(h.server, id).ifPresent(e -> all.set(e, level)));
            });
            out.setDamageValue(r.damage());
            if (r.cost() > 0) {
                // Combining stays possible however often it was done.
                out.set(DataComponents.REPAIR_COST, Math.max(left.getOrDefault(DataComponents.REPAIR_COST, 0), right.getOrDefault(DataComponents.REPAIR_COST, 0)));
                if (name != null && !name.isBlank() && !name.equals(left.getHoverName().getString())) out.set(DataComponents.CUSTOM_NAME, Component.literal(name));
            }
        }
        menu.getSlot(2).set(out);
        menu.broadcastChanges();
        return r.cost();
    }
}

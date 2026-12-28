package com.feastandfamine.paper;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.ItemSpec;
import com.feastandfamine.common.hardship.HardshipPlatform;
import com.feastandfamine.common.hardship.MobBody;
import com.feastandfamine.common.hardship.MobProfile;
import com.feastandfamine.paper.scheduler.PlatformScheduler;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.GameMode;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.stream.IntStream;

/** What hardship needs from Paper, Purpur or Folia. */
final class PaperHardship implements HardshipPlatform {

    private final Plugin plugin;
    private final PlatformScheduler scheduler;
    private final OutlineColors outlines;

    PaperHardship(Plugin plugin, PlatformScheduler scheduler, Logger logger) {
        this.plugin = plugin;
        this.scheduler = scheduler;
        this.outlines = new OutlineColors(folia(), logger);
    }

    Plugin plugin() { return plugin; }
    boolean folia() { return scheduler.platformName().equals("folia"); }
    OutlineColors outlines() { return outlines; }

    static PotionEffectType effect(NamespacedKey key) {
        return RegistryAccess.registryAccess().getRegistry(RegistryKey.MOB_EFFECT).get(key);
    }

    @Override
    public List<Spot> players() {
        List<Spot> out = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            Location at = p.getLocation();
            GameMode mode = p.getGameMode();
            out.add(new Spot(p.getUniqueId(), p.getName(), p.getWorld().getKey().toString(), at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch(),
                    !p.isDead() && (mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE)));
        }
        return out;
    }

    @Override public void runGlobal(Runnable task) { scheduler.runGlobal(task); }

    @Override
    public boolean known(Kind kind, String id) {
        NamespacedKey key = NamespacedKey.fromString(id);
        if (key == null) return false;
        return switch (kind) {
            case MOB -> type(id) != null;
            case ITEM -> PaperItems.known(id);
            case ENCHANTMENT -> PaperItems.enchantment(id) != null;
            case EFFECT -> effect(key) != null;
            case BLOCK -> {
                Material m = Registry.MATERIAL.get(key);
                yield m != null && m.isBlock();
            }
        };
    }

    private static EntityType type(String id) {
        NamespacedKey key = NamespacedKey.fromString(id);
        EntityType type = key == null ? null : Registry.ENTITY_TYPE.get(key);
        return type == null || type.getEntityClass() == null || !Mob.class.isAssignableFrom(type.getEntityClass()) ? null : type;
    }

    @Override
    public void give(UUID player, List<ItemSpec> items, Consumer<List<Integer>> undelivered) {
        List<Integer> all = IntStream.range(0, items.size()).boxed().toList();
        Player p = Bukkit.getPlayer(player);
        Runnable none = () -> runGlobal(() -> undelivered.accept(all));
        if (p == null || !p.getScheduler().execute(plugin, () -> {
            List<Integer> left = new ArrayList<>();
            for (int i = 0; i < items.size(); i++) {
                ItemStack stack = PaperItems.create(items.get(i));
                if (stack.isEmpty()) continue;
                if (p.isDead()) {
                    left.add(i);
                    continue;
                }
                int amount = stack.getAmount();
                for (ItemStack rest : p.getInventory().addItem(stack).values()) {
                    if (rest.getAmount() == amount) left.add(i);
                    else p.getWorld().dropItem(p.getLocation(), rest); // half of it fit
                }
            }
            runGlobal(() -> undelivered.accept(left));
        }, none, 1)) none.run();
    }

    // --- placing mobs --------------------------------------------------------------------------------

    @Override
    public void place(UUID player, String mob, MobProfile profile, double min, double max, Consumer<MobBody> result) {
        EntityType type = type(mob);
        Player near = player == null ? null : Bukkit.getPlayer(player);
        if (type == null || player != null && near == null) {
            result.accept(null);
            return;
        }
        if (near != null) {
            scheduler.runFor(near, () -> result.accept(placeAround(near.getLocation(), false, type, profile, min, max)));
            return;
        }
        Location spawn = Bukkit.getWorlds().get(0).getSpawnLocation();
        int r = (int) Math.ceil(max), x = spawn.getBlockX(), z = spawn.getBlockZ();
        spawn.getWorld().getChunksAtAsync((x - r) >> 4, (z - r) >> 4, (x + r) >> 4, (z + r) >> 4, true,
                () -> Bukkit.getRegionScheduler().execute(plugin, spawn, () -> result.accept(placeAround(spawn, true, type, profile, min, max))));
    }

    private MobBody placeAround(Location center, boolean surface, EntityType type, MobProfile profile, double min, double max) {
        World world = center.getWorld();
        if (world.getDifficulty() == Difficulty.PEACEFUL) return null;
        ThreadLocalRandom random = ThreadLocalRandom.current();
        // First dry land, then anything one can stand or swim in.
        for (int i = 0; i < 48; i++) {
            double angle = random.nextDouble(Math.PI * 2), r = random.nextDouble(min, max + 0.01);
            Location at = center.clone().add(Math.cos(angle) * r, 0, Math.sin(angle) * r);
            if (!world.isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4) || !Bukkit.isOwnedByCurrentRegion(at)) continue;
            at.set(at.getBlockX() + 0.5, at.getY(), at.getBlockZ() + 0.5);
            int from = surface ? world.getHighestBlockYAt(at.getBlockX(), at.getBlockZ(), HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1 : center.getBlockY() + 5;
            for (int y = from; y > from - (surface ? 1 : 10); y--) {
                if (!free(world.getBlockAt(at.getBlockX(), y - 1, at.getBlockZ()), i >= 24)
                        || !world.getBlockAt(at.getBlockX(), y, at.getBlockZ()).isPassable() || !world.getBlockAt(at.getBlockX(), y + 1, at.getBlockZ()).isPassable()
                        || !world.getBlockAt(at.getBlockX(), y + 2, at.getBlockZ()).isPassable()) continue;
                at.setY(y);
                return spawn(at, type, profile);
            }
        }
        return null;
    }

    private static boolean free(Block below, boolean water) {
        return below.isSolid() && below.getType() != Material.MAGMA_BLOCK && below.getType() != Material.CACTUS || water && below.getType() == Material.WATER;
    }

    /** One of the mod's own: nothing about it is random. Null if something prevents it. */
    MobBody spawn(Location at, EntityType type, MobProfile profile) {
        Entity e = at.getWorld().spawn(at, type.getEntityClass(), false, entity -> PaperBody.apply(profile, (Mob) entity));
        return ready(e, profile);
    }

    /** As if it had spawned naturally, in place of another. */
    MobBody spawnNaturally(Location at, String mob, MobProfile profile) {
        EntityType type = type(mob);
        if (type == null) return null;
        return ready(at.getWorld().spawn(at, type.getEntityClass(), SpawnReason.NATURAL, entity -> PaperBody.apply(profile, (Mob) entity)), profile);
    }

    private MobBody ready(Entity e, MobProfile profile) {
        if (!e.isValid()) return null;
        if (profile.glow() != null) outlines.color(e, profile.glow());
        return new PaperBody(this, (Mob) e);
    }

    // --- world ---------------------------------------------------------------------------------------

    private static World main() { return Bukkit.getWorlds().get(0); }

    @Override
    public Place spawn() {
        Location s = main().getSpawnLocation();
        return new Place(main().getKey().toString(), s.getX(), s.getY(), s.getZ());
    }

    @Override public long time() { return main().getFullTime(); }

    @Override
    public void time(long total, boolean now) {
        long current = main().getFullTime();
        if (current != total && (now || Math.abs(current - total) >= 20)) main().setFullTime(total);
    }

    @Override public double tickMillis() {
        try {
            return Bukkit.getAverageTickTime();
        } catch (UnsupportedOperationException e) {
            return 0; // Folia: every region has its own
        }
    }
}

package com.feastandfamine.paper;

import com.feastandfamine.common.gameplay.GameplayModifiers;
import com.feastandfamine.paper.scheduler.PlatformScheduler;
import org.bukkit.Difficulty;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityExhaustionEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;

/**
 * The food effects of the current world state, through Bukkit events (what {@code FoodDataMixin}
 * does on Fabric): exhaustion, nutrition and saturation from eating, and natural regeneration.
 * Events fire on the thread that owns the player.
 */
final class FoodListener implements Listener {

    private static final int MAX_FOOD = 20;

    private final PlatformScheduler scheduler;

    FoodListener(PlatformScheduler scheduler) {
        this.scheduler = scheduler;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onExhaustion(EntityExhaustionEvent event) {
        float amount = event.getExhaustion();
        if (event.getExhaustionReason() == EntityExhaustionEvent.ExhaustionReason.REGEN) {
            amount = GameplayModifiers.regenerationCost(amount);
        }
        event.setExhaustion(GameplayModifiers.exhaustion(amount));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onRegain(EntityRegainHealthEvent event) {
        if (!(event.getEntity() instanceof Player) || event.getRegainReason() != EntityRegainHealthEvent.RegainReason.SATIATED) return;
        float amount = GameplayModifiers.regeneration((float) event.getAmount());
        if (amount > 0f) event.setAmount(amount);
        else event.setCancelled(true);
    }

    /**
     * Food was eaten. The event carries the new food level but not the saturation, which the
     * server adds right after it; that part is corrected one tick later.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFood(FoodLevelChangeEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        int before = player.getFoodLevel();
        int gained = event.getFoodLevel() - before;
        if (gained <= 0) return; // getting hungrier: already scaled as exhaustion
        // Peaceful refills the bar by itself; that is not eating.
        if (event.getItem() == null && player.getWorld().getDifficulty() == Difficulty.PEACEFUL) return;
        event.setFoodLevel(Math.min(MAX_FOOD, before + GameplayModifiers.nutrition(gained)));

        float saturationBefore = player.getSaturation();
        scheduler.runForNextTick(player, () -> {
            float restored = player.getSaturation() - saturationBefore;
            if (restored <= 0f) return;
            float wanted = Math.min(player.getFoodLevel(), saturationBefore + GameplayModifiers.saturation(restored));
            if (wanted == player.getSaturation()) return;
            player.setSaturation(wanted);
            player.sendHealthUpdate(); // the server only sends it by itself when the food level changes
        });
    }
}

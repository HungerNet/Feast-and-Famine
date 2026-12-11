package fafboottest;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Test-only helper for the Feast and Famine boot test. Loads FoodData at startup so that the
 * FoodDataMixin is applied (defaultRequire 1: a bad target fails here), and on 26.x (Mojang
 * names at runtime) exercises the nutrition and exhaustion hooks whenever a trigger file appears.
 */
public final class BootTest implements net.fabricmc.api.DedicatedServerModInitializer {
    private static void log(String message) {
        System.out.println("[FAF-BOOTTEST] " + message);
    }

    @Override
    public void onInitializeServer() {
        String name = System.getProperty("faf.boottest.fooddata", "net.minecraft.world.food.FoodData");
        Class<?> food;
        try {
            food = Class.forName(name, true, BootTest.class.getClassLoader());
            log("FoodData loaded with mixins: " + food.getName());
        } catch (Throwable t) {
            log("FoodData load FAILED: " + t);
            t.printStackTrace(System.out);
            return;
        }
        if (!Boolean.getBoolean("faf.boottest.functional")) return;
        Thread thread = new Thread(() -> watch(food), "FAF-BootTest");
        thread.setDaemon(true);
        thread.start();
    }

    private static void watch(Class<?> food) {
        Path trigger = Path.of("faf-boottest-trigger");
        while (true) {
            try {
                if (Files.exists(trigger)) {
                    String label = Files.readString(trigger).trim();
                    Files.delete(trigger);
                    Object data = food.getConstructor().newInstance();
                    food.getMethod("setFoodLevel", int.class).invoke(data, 10);
                    food.getMethod("setSaturation", float.class).invoke(data, 0f);
                    Method eat = food.getMethod("eat", int.class, float.class);
                    eat.invoke(data, 4, 0.5f);
                    int level = (int) food.getMethod("getFoodLevel").invoke(data);
                    food.getMethod("addExhaustion", float.class).invoke(data, 1.0f);
                    Field exhaustion = food.getDeclaredField("exhaustionLevel");
                    exhaustion.setAccessible(true);
                    log("FOOD " + label + " nutrition(10+4)=" + level + " exhaustion(1.0)=" + exhaustion.getFloat(data));
                }
                Thread.sleep(250);
            } catch (Throwable t) {
                log("functional check FAILED: " + t);
                return;
            }
        }
    }
}

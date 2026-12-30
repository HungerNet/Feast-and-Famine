package com.feastandfamine.paper;

import com.feastandfamine.common.config.ItemSpec;
import com.feastandfamine.common.display.DisplayText;
import com.google.common.collect.LinkedHashMultimap;
import com.google.common.collect.Multimap;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/** Makes items out of {@link ItemSpec}s. */
final class PaperItems {

    /** Marks unique items; Fabric writes the same data. */
    static final NamespacedKey MARKER = new NamespacedKey("feastandfamine", "item");
    private static final NamespacedKey REACH = new NamespacedKey("feastandfamine", "reach");

    private PaperItems() {}

    static Enchantment enchantment(String id) {
        NamespacedKey key = NamespacedKey.fromString(id);
        return key == null ? null : RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT).get(key);
    }

    static boolean known(String id) {
        try {
            return !Bukkit.getItemFactory().createItemStack(id).isEmpty();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Empty when this Minecraft version does not have the item. */
    static ItemStack create(ItemSpec spec) {
        ItemStack item;
        try {
            item = Bukkit.getItemFactory().createItemStack(spec.id());
        } catch (IllegalArgumentException e) {
            return ItemStack.empty();
        }
        ThreadLocalRandom random = ThreadLocalRandom.current();
        ItemSpec s = spec.roll(random);
        if (s.minLevels() > 0) item = Bukkit.getItemFactory().enchantWithLevels(item, s.minLevels(), false, random);
        item.setAmount(Math.max(1, s.minCount()));
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return item;
        for (Map.Entry<String, Integer> e : s.enchantments().entrySet()) {
            Enchantment enchantment = enchantment(e.getKey());
            if (enchantment == null) continue;
            if (meta instanceof EnchantmentStorageMeta book) book.addStoredEnchant(enchantment, e.getValue(), true);
            else meta.addEnchant(enchantment, e.getValue(), true);
        }
        if (!s.name().isEmpty()) meta.displayName(text(s.name()));
        if (!s.lore().isEmpty()) {
            List<Component> lore = new ArrayList<>();
            for (String line : s.lore()) lore.add(text(line));
            meta.lore(lore);
        }
        if (!s.marker().isEmpty()) meta.getPersistentDataContainer().set(MARKER, PersistentDataType.STRING, s.marker());
        if (s.reach() != 0) {
            // Own modifiers replace the item's usual ones (damage, speed), so those are written down as well.
            Multimap<Attribute, AttributeModifier> all = LinkedHashMultimap.create(item.getType().getDefaultAttributeModifiers(EquipmentSlot.HAND));
            all.put(Attribute.ENTITY_INTERACTION_RANGE, new AttributeModifier(REACH, s.reach(), AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));
            meta.setAttributeModifiers(all);
        }
        if (s.worn() && meta instanceof Damageable d && item.getType().getMaxDurability() > 0) {
            d.setDamage((int) (item.getType().getMaxDurability() * random.nextDouble(0.2, 0.8)));
        }
        item.setItemMeta(meta);
        return item;
    }

    /** Which unique item it is, or null. */
    static String marker(ItemStack item) {
        return item == null || item.getType() == Material.AIR || !item.hasItemMeta() ? null
                : item.getItemMeta().getPersistentDataContainer().get(MARKER, PersistentDataType.STRING);
    }

    /** Item names are italic unless they say otherwise. */
    private static Component text(String formatted) {
        return PaperMessages.text(DisplayText.colorize(formatted)).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }
}

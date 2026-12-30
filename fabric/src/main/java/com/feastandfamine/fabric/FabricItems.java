package com.feastandfamine.fabric;

import com.feastandfamine.common.config.ItemSpec;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/** Makes items out of {@link ItemSpec}s. */
final class FabricItems {

    /** Where Paper keeps a plugin's data on an item, so unique items are recognised on either loader. */
    private static final String DATA = "PublicBukkitValues", MARKER = "feastandfamine:item";
    private static final Style NOT_ITALIC = Style.EMPTY.withItalic(false);

    private FabricItems() {}

    static Optional<? extends Holder<Enchantment>> enchantment(MinecraftServer server, String id) {
        ResourceKey<Enchantment> key = FabricCompat.key(Registries.ENCHANTMENT, id);
        return key == null ? Optional.empty() : server.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).get(key);
    }

    static boolean known(String id) {
        return FabricCompat.find(BuiltInRegistries.ITEM, id).filter(i -> i != Items.AIR).isPresent();
    }

    /** Empty when this Minecraft version does not have the item. */
    static ItemStack create(MinecraftServer server, ItemSpec spec) {
        Optional<Item> type = FabricCompat.find(BuiltInRegistries.ITEM, spec.id());
        if (type.isEmpty() || type.get() == Items.AIR) return ItemStack.EMPTY;
        ThreadLocalRandom random = ThreadLocalRandom.current();
        ItemSpec s = spec.roll(random);
        ItemStack item = new ItemStack(type.get());
        if (s.minLevels() > 0) {
            var table = server.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).get(EnchantmentTags.IN_ENCHANTING_TABLE);
            if (table.isPresent()) {
                item = EnchantmentHelper.enchantItem(RandomSource.create(random.nextLong()), item, s.minLevels(), server.registryAccess(), table);
            }
        }
        item.setCount(Math.max(1, s.minCount()));
        for (Map.Entry<String, Integer> e : s.enchantments().entrySet()) {
            Holder<Enchantment> enchantment = enchantment(server, e.getKey()).orElse(null);
            if (enchantment != null) item.enchant(enchantment, e.getValue());
        }
        if (!s.name().isEmpty()) item.set(DataComponents.CUSTOM_NAME, FabricText.of(s.name(), NOT_ITALIC, null));
        if (!s.lore().isEmpty()) {
            List<Component> lore = new ArrayList<>();
            for (String line : s.lore()) lore.add(FabricText.of(line, NOT_ITALIC, null));
            item.set(DataComponents.LORE, new ItemLore(lore));
        }
        if (!s.marker().isEmpty()) {
            CompoundTag data = new CompoundTag();
            data.putString(MARKER, s.marker());
            CustomData.update(DataComponents.CUSTOM_DATA, item, tag -> tag.put(DATA, data));
        }
        if (s.reach() != 0) {
            // Added to the item's usual ones (damage, speed).
            item.set(DataComponents.ATTRIBUTE_MODIFIERS, item.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY)
                    .withModifierAdded(Attributes.ENTITY_INTERACTION_RANGE, FabricCompat.reach(s.reach()), EquipmentSlotGroup.MAINHAND));
        }
        if (s.worn()) wear(item, 0.2, 0.8);
        return item;
    }

    /** Uses up some of its durability. */
    static void wear(ItemStack item, double min, double max) {
        if (item.getMaxDamage() > 0) item.setDamageValue((int) (item.getMaxDamage() * ThreadLocalRandom.current().nextDouble(min, max)));
    }

    /** Which unique item it is, or null. */
    static String marker(ItemStack item) {
        CustomData data = item.get(DataComponents.CUSTOM_DATA);
        return data != null && data.copyTag().get(DATA) instanceof CompoundTag values && values.get(MARKER) instanceof StringTag marker
                ? FabricCompat.text(marker) : null;
    }
}

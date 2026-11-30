package cc.sighs.twclassical.characters;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.ArrowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.equipment.ArmorMaterial;
import net.minecraft.world.item.equipment.ArmorMaterials;
import net.minecraft.world.item.equipment.ArmorType;
import net.minecraft.world.item.equipment.Equippable;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Iron-tier equipment used by the classes tables and starting kits; no real-time combat behavior. */
public final class DndEquipmentItems {
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("dndturn");
    public static final DeferredRegister<CreativeModeTab> TABS =
        DeferredRegister.create(Registries.CREATIVE_MODE_TAB, "dndturn");
    private static final List<DeferredItem<Item>> ALL = new ArrayList<>();
    private static final DeferredItem<Item> IRON_ARROW = ammunition("iron_arrow", ArrowItem::new);
    private static final DeferredItem<Item> IRON_BOLT = ammunition("iron_bolt", ArrowItem::new);

    private static DeferredItem<Item> ammunition(String id, java.util.function.Function<Item.Properties, Item> factory) {
        var item = ITEMS.registerItem(id, factory, () -> new Item.Properties()
            .component(DataComponents.LORE, new ItemLore(List.of(Component.translatable("tooltip.dndturn.ammunition")))));
        ALL.add(item);
        return item;
    }

    public static boolean supportsAmmunition(Item weapon, ItemStack ammo) {
        return ammo.is(net.minecraft.world.item.Items.ARROW)
            || weapon instanceof BowItem && ammo.is(IRON_ARROW.get())
            || weapon instanceof CrossbowItem && ammo.is(IRON_BOLT.get());
    }

    static {
        ammunition("iron_blowgun_needle", Item::new);
        for (String itemId : IronEquipment.WEAPONS.keySet()) {
            String id = Identifier.parse(itemId).getPath();
            String type = id.substring("iron_".length());
            var spec = IronEquipment.WEAPONS.get(itemId);
            List<Component> lore = new ArrayList<>();
            if (spec.dice() > 0) {
                String dice = spec.dice() + "d" + spec.sides();
                lore.add(Component.translatable("tooltip.dndturn.damage", dice,
                    Component.translatable("damage_type.dndturn." + spec.damageType().id())));
                if (spec.versatileSides() > 0) {
                    String versatile = spec.dice() + "d" + spec.versatileSides();
                    lore.add(Component.translatable("tooltip.dndturn.versatile", versatile,
                        Component.translatable("damage_type.dndturn." + spec.damageType().id())));
                }
            }
            if (!spec.properties().isEmpty()) lore.add(tagLine(spec.properties()));
            ALL.add(ITEMS.registerItem(id, properties -> weapon(type, properties), () -> new Item.Properties()
                .durability(250)
                .component(DataComponents.LORE, new ItemLore(lore))));
        }
        for (String set : IronEquipment.ARMOR.keySet()) {
            var spec = IronEquipment.ARMOR.get(set);
            ArmorMaterial material = switch (spec.category()) {
                case LIGHT -> ArmorMaterials.LEATHER;
                case MEDIUM -> ArmorMaterials.CHAINMAIL;
                default -> ArmorMaterials.IRON;
            };
            for (ArmorType type : List.of(ArmorType.HELMET, ArmorType.CHESTPLATE,
                    ArmorType.LEGGINGS, ArmorType.BOOTS)) {
                String id = Identifier.parse(set).getPath() + "_" + type.getSerializedName();
                List<Component> lore = new ArrayList<>();
                lore.add(Component.translatable("tooltip.dndturn.armor", spec.baseAc(),
                    Component.translatable("armor_category.dndturn." + spec.category().name().toLowerCase(java.util.Locale.ROOT))));
                if (spec.strength() > 0) lore.add(Component.translatable("tooltip.dndturn.strength", spec.strength()));
                if (spec.stealth()) lore.add(Component.translatable("tooltip.dndturn.stealth"));
                ALL.add(ITEMS.registerItem(id, Item::new, () -> new Item.Properties()
                    .durability(type.getDurability(material.durability()))
                    .component(DataComponents.LORE, new ItemLore(lore))
                    .component(DataComponents.EQUIPPABLE, Equippable.builder(type.getSlot())
                        .setAsset(material.assetId())
                        .setEquipSound(material.equipSound())
                        .build())
                    .component(DataComponents.ATTRIBUTE_MODIFIERS, material.createAttributes(type))));
            }
        }
    }

    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> EQUIPMENT_TAB = TABS.register("equipment",
        () -> CreativeModeTab.builder()
            .title(Component.translatable("itemGroup.dndturn.equipment"))
            .icon(() -> new ItemStack(ALL.get(0).get()))
            .displayItems((parameters, output) -> {
                for (DeferredItem<Item> item : ALL) output.accept(item.get());
            }).build());

    public static void register(IEventBus eventBus) {
        cc.sighs.tactiweave.platform.server.character.CharacterContentLoader.registerOrdinaryAmmo(
            java.util.Set.of(IRON_ARROW.getId().toString(), IRON_BOLT.getId().toString()));
        cc.sighs.tactiweave.platform.server.character.CharacterContentLoader.registerEquipment(
            IronEquipment.WEAPONS, IronEquipment.armorProfiles());
        ITEMS.register(eventBus);
        TABS.register(eventBus);
    }

    private static Item weapon(String type, Item.Properties properties) {
        return switch (type) {
            case "longbow", "shortbow" -> new BowItem(properties) {
                @Override public java.util.function.Predicate<ItemStack> getAllSupportedProjectiles() {
                    return super.getAllSupportedProjectiles().and(ammo -> !ammo.is(IRON_BOLT.get()));
                }
            };
            case "light_crossbow", "hand_crossbow", "heavy_crossbow" -> new CrossbowItem(properties) {
                @Override public java.util.function.Predicate<ItemStack> getAllSupportedProjectiles() {
                    return super.getAllSupportedProjectiles().and(ammo -> !ammo.is(IRON_ARROW.get()));
                }
                @Override public java.util.function.Predicate<ItemStack> getSupportedHeldProjectiles() {
                    return super.getSupportedHeldProjectiles().and(ammo -> !ammo.is(IRON_ARROW.get()));
                }
            };
            default -> new Item(properties);
        };
    }

    private static Component tagLine(java.util.Set<cc.sighs.tactiweave.domain.character.EquipmentRules.Property> properties) {
        var line = Component.literal("");
        boolean first = true;
        for (var property : properties.stream().sorted().toList()) {
            if (!first) line.append(", ");
            String key = property.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
            line.append(Component.translatable("weapon_property.dndturn." + key));
            first = false;
        }
        return line;
    }

    private static String title(String value) {
        StringBuilder out = new StringBuilder();
        for (String part : value.split("_")) {
            if (!out.isEmpty()) out.append(' ');
            out.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return out.toString();
    }
}

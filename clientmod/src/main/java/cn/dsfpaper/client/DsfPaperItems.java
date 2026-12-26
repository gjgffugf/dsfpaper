package cn.dsfpaper.client;

import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;

/** 单运行时（离线单人 / 内置服务端）使用的两类符咒物品 */
public final class DsfPaperItems {

    public static final ResourceKey<Item> STUN_KEY = ResourceKey.create(Registries.ITEM,
            Identifier.fromNamespaceAndPath("dsfpaper", "stun_talisman"));
    public static final ResourceKey<Item> TRACK_KEY = ResourceKey.create(Registries.ITEM,
            Identifier.fromNamespaceAndPath("dsfpaper", "track_talisman"));
    public static final ResourceKey<Item> EXORCISM_KEY = ResourceKey.create(Registries.ITEM,
            Identifier.fromNamespaceAndPath("dsfpaper", "exorcism_finger"));

    public static final Item STUN = Registry.register(BuiltInRegistries.ITEM, STUN_KEY,
            new Item(new Item.Properties().setId(STUN_KEY)));
    public static final Item TRACK = Registry.register(BuiltInRegistries.ITEM, TRACK_KEY,
            new Item(new Item.Properties().setId(TRACK_KEY)));
    /** 化魔指：左键发射符咒光束，递归连锁后定身并天降光柱斩杀 */
    public static final Item EXORCISM = Registry.register(BuiltInRegistries.ITEM, EXORCISM_KEY,
            new Item(new Item.Properties().setId(EXORCISM_KEY)));

    private DsfPaperItems() { }

    public static void init() {
        ItemGroupEvents.modifyEntriesEvent(CreativeModeTabs.INGREDIENTS).register(entries -> {
            entries.accept(STUN);
            entries.accept(TRACK);
            entries.accept(EXORCISM);
        });
    }
}

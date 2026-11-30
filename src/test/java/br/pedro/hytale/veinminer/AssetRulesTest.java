package br.pedro.hytale.veinminer;

import com.hypixel.hytale.server.core.asset.type.item.config.Item;
import com.hypixel.hytale.server.core.asset.type.item.config.ItemTool;
import com.hypixel.hytale.server.core.asset.type.item.config.ItemToolSpec;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockGathering;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockBreakingDropType;
import java.util.Set;

public final class AssetRulesTest {
    private static final class Tool extends Item {
        Tool(String id, float woods, float rocks) {
            this(id, new ItemToolSpec("Woods", woods, 1), new ItemToolSpec("Rocks", rocks, 1));
        }

        Tool(String id, ItemToolSpec... specs) {
            super(id);
            tool = new ItemTool(specs, 1, null);
        }
    }
    private static final class Gathering extends BlockGathering {
        Gathering(String type) { breaking = new BlockBreakingDropType(type, 1, 1, null, null); }
    }
    private static final class Block extends BlockType {
        private final Item item;
        Block(String id, String gather, String... itemCategories) {
            super(id);
            item = new Item(id) { @Override public String[] getCategories() { return itemCategories; } };
            gathering = new Gathering(gather);
        }
        @Override public Item getItem() { return item; }
    }
    public static void main(String[] args) throws Exception {
        try {
            verifyDrops();
            var pick = new Tool("OtherMod:Tool_Pickaxe_Ruby", 0.05f, 0.35f);
            var axe = new Tool("OtherMod:Tool_Hatchet_Ruby", 0.2f, 0.05f);
            check(AssetRules.defaultMode(pick) == PlayerSettings.ToolBlockMode.ORES, "Mod pickaxe");
            check(AssetRules.defaultMode(axe) == PlayerSettings.ToolBlockMode.LOGS, "Mod hatchet");
            check(AssetRules.defaultMode(new Tool("OtherMod:Drill", 0, 0.8f)) == PlayerSettings.ToolBlockMode.ORES, "Recognize mining specs with custom ID");
            check(AssetRules.defaultMode(new Tool("OtherMod:LumberTool", 0.8f, 0.1f)) == PlayerSettings.ToolBlockMode.LOGS, "Recognize wood specs with custom ID");
            var ore = new Block("OtherMod:RubyDeposit", "OreRuby");
            var categoryOre = new Block("OtherMod:CustomDeposit", "CustomGather", "Blocks.Ores");
            var log = new Block("OtherMod:Tree_Log", "CustomGather");
            var planks = new Block("OtherMod:Planks", "Woods", "Blocks.Wood");
            check(AssetRules.ore(ore) && AssetRules.ore(categoryOre), "Mod ores from gather type or categories");
            check(AssetRules.log(log) && !AssetRules.log(planks), "Only actual logs are automatically selected");
            var settings = new PlayerSettings(Set.of(ore.getId(), log.getId(), planks.getId()), Set.of(pick.getId(), axe.getId()), 8, PlayerSettings.Activation.CROUCH);
            check(AssetRules.allows(settings, pick, ore) && !AssetRules.allows(settings, pick, log), "Pickaxe restrictions");
            check(AssetRules.allows(settings, axe, log) && !AssetRules.allows(settings, axe, ore), "Hatchet restrictions");
            check(AssetRules.allows(settings, axe, planks), "LOGS mode accepts selected blocks with Woods gathering");
            check(!AssetRules.allows(settings, axe, new Block("OtherMod:WoodenDoor", "Woods")),
                "LOGS mode requires block selection for crafted wood");
            var all = new PlayerSettings(settings.blocks(), settings.tools(), 8, settings.activation(), java.util.Map.of(axe.getId(), PlayerSettings.ToolBlockMode.ALL));
            check(AssetRules.allows(all, axe, planks), "All permits selected planks");
            check(!AssetRules.allows(all, axe, categoryOre), "All still respects global block selection");
            var oreOnlyHatchet = new PlayerSettings(settings.blocks(), settings.tools(), 8, settings.activation(),
                java.util.Map.of(axe.getId(), PlayerSettings.ToolBlockMode.ORES));
            check(!AssetRules.allows(oreOnlyHatchet, axe, log), "Hatchet explicitly set to ORES cannot vein mine logs");
            check(!AssetRules.allows(oreOnlyHatchet, axe, planks), "Hatchet explicitly set to ORES cannot vein mine planks");
            check(AssetRules.allows(oreOnlyHatchet, axe, ore), "Hatchet explicitly set to ORES can vein mine selected ore");
            var misleadingLog = new Block("Ore:Tree_Log", "Woods", "Blocks.Ores");
            check(!AssetRules.ore(misleadingLog) && AssetRules.log(misleadingLog), "Wood is never classified as ore due to mod namespace or inherited ore category");
            verifyStoneMining(pick, axe);
            verifyMetalMining(pick);
            verifySoilMining();
            System.out.println("Asset rules: mod tools, ore/log classification and per-tool restrictions passed.");
        } catch (Throwable failure) {
            var trace = new java.io.StringWriter();
            failure.printStackTrace(new java.io.PrintWriter(trace));
            java.nio.file.Files.writeString(java.nio.file.Path.of("build/asset-rules-test-error.txt"), trace.toString());
            throw failure;
        }
    }

    private static void verifySoilMining() {
        var shovel = new Tool("Tool_Shovel_Iron", 0.05f, 0.05f);
        var modShovel = new Item("OtherMod:Excavator") {
            @Override public String[] getCategories() { return new String[] {"Items.Tools.Shovels"}; }
        };
        check(AssetRules.defaultMode(shovel) == PlayerSettings.ToolBlockMode.DIRT_SAND, "Base shovel defaults to DIRT/SAND");
        check(AssetRules.defaultMode(modShovel) == PlayerSettings.ToolBlockMode.DIRT_SAND, "Mod shovel recognized by its category");
        var soils = java.util.List.of(
            new Block("Soil_Sand", "Soils"),
            new Block("Soil_Gravel", "Soils", "Blocks.Rocks"),
            new Block("OtherMod:VolcanicAsh", "Soils"));
        var stone = new Block("Rock_Sandstone", "Rocks");
        var selected = new java.util.HashSet<String>();
        soils.forEach(block -> selected.add(block.getId()));
        selected.add(stone.getId());
        var settings = new PlayerSettings(selected, Set.of(shovel.getId()), 8, PlayerSettings.Activation.CROUCH);
        for (var block : soils) {
            check(AssetRules.allows(settings, shovel, block), "DIRT/SAND accepts selected soil: " + block.getId());
        }
        check(!AssetRules.allows(settings, shovel, stone), "DIRT/SAND rejects sandstone");
        check(!AssetRules.allows(settings, shovel, new Block("Soil_Clay", "Soils")), "DIRT/SAND requires block selection");
    }

    private static void verifyStoneMining(Item pick, Item axe) {
        var stone = new Block("Rock_Stone", "Rocks", "Blocks.Rocks");
        var volcanicBrick = new Block("Rock_Volcanic_Brick", "VolcanicRocks");
        var modStone = new Block("OtherMod:MarbleTiles", "CustomGather", "Blocks.Rocks");
        var ice = new Block("Rock_Ice_Stalactite_Large", "Pickaxe_Tier0");
        var gravel = new Block("Soil_Gravel", "Soils", "Blocks.Rocks");
        var settings = new PlayerSettings(Set.of(stone.getId(), volcanicBrick.getId(), modStone.getId(), ice.getId(), gravel.getId()),
            Set.of(pick.getId(), axe.getId()), 8, PlayerSettings.Activation.CROUCH);
        for (var block : java.util.List.of(stone, volcanicBrick, modStone, ice)) {
            check(AssetRules.allows(settings, pick, block), "ORES mode accepts selected stone: " + block.getId());
            check(!AssetRules.allows(settings, axe, block), "LOGS mode rejects stone: " + block.getId());
            check(!AssetRules.ore(block), "Stone stays out of automatic ore selection and Lucky Mining");
        }
        check(!AssetRules.allows(settings, pick, gravel), "Gravel uses soil gathering, despite the catalog category");
        var unselected = new PlayerSettings(Set.of(), settings.tools(), 8, settings.activation());
        check(!AssetRules.allows(unselected, pick, stone), "Stone must be manually selected");
        var everything = new PlayerSettings(settings.blocks(), settings.tools(), 8, settings.activation(),
            java.util.Map.of(pick.getId(), PlayerSettings.ToolBlockMode.ALL));
        check(AssetRules.allows(everything, pick, stone), "Everything still accepts selected stone");
    }

    private static void verifyMetalMining(Item pick) {
        var metal = new Block("Metal_Goblin_Iron_Bars", "Metals");
        var scrap = new Block("Deco_Scrap_Pile_Shiny", "GoblinMetal");
        var mithril = new Tool("Tool_Pickaxe_Mithril", new ItemToolSpec("Metals", 0.5f, 1),
            new ItemToolSpec("GoblinMetal", 0.5f, 1));
        var iron = new Tool("Tool_Pickaxe_Iron", new ItemToolSpec("Metals", 0.001f, 1) {
            @Override public boolean isIncorrect() { return true; }
        }, new ItemToolSpec("GoblinMetal", 0.34f, 1));
        var settings = new PlayerSettings(Set.of(metal.getId(), scrap.getId()),
            Set.of(pick.getId(), mithril.getId(), iron.getId()), 8, PlayerSettings.Activation.CROUCH);
        check(AssetRules.allows(settings, mithril, metal), "ORES accepts selected metal with a matching tool spec");
        check(!AssetRules.allows(settings, iron, metal) && !AssetRules.allows(settings, pick, metal),
            "ORES rejects metal when the tool spec is incorrect or absent");
        check(AssetRules.allows(settings, iron, scrap), "ORES accepts selected GoblinMetal with a matching tool spec");
        check(!AssetRules.ore(metal) && !AssetRules.ore(scrap), "Metal categories stay out of automatic ore selection");
    }

    private static final class DropStack extends com.hypixel.hytale.server.core.inventory.ItemStack {
        DropStack() {
            itemId = "OtherMod:Ruby";
            quantity = 3;
            metadata = new org.bson.BsonDocument("Custom", new org.bson.BsonString("preserved"));
        }
    }

    @SuppressWarnings("unchecked")
    private static void verifyDrops() {
        var registry = new com.hypixel.hytale.component.ComponentRegistry<com.hypixel.hytale.server.core.universe.world.storage.EntityStore>();
        var itemType = registry.registerComponent(com.hypixel.hytale.server.core.modules.entity.item.ItemComponent.class,
            com.hypixel.hytale.server.core.modules.entity.item.ItemComponent::new);
        var transformType = registry.registerComponent(com.hypixel.hytale.server.core.modules.entity.component.TransformComponent.class,
            com.hypixel.hytale.server.core.modules.entity.component.TransformComponent::new);
        var item = registry.newHolder();
        var stack = new DropStack();
        item.addComponent(itemType, new com.hypixel.hytale.server.core.modules.entity.item.ItemComponent(stack));
        var transform = new com.hypixel.hytale.server.core.modules.entity.component.TransformComponent();
        transform.setPosition(new org.joml.Vector3d(12.5, 60.5, -4.5));
        item.addComponent(transformType, transform);
        var other = registry.newHolder();
        var otherTransform = new com.hypixel.hytale.server.core.modules.entity.component.TransformComponent();
        otherTransform.setPosition(new org.joml.Vector3d(100, 30, 100));
        other.addComponent(transformType, otherTransform);
        var inserted = new java.util.ArrayList<Object>();
        var delegate = (com.hypixel.hytale.component.ComponentAccessor<com.hypixel.hytale.server.core.universe.world.storage.EntityStore>)
            java.lang.reflect.Proxy.newProxyInstance(AssetRulesTest.class.getClassLoader(),
                new Class<?>[] {com.hypixel.hytale.component.ComponentAccessor.class}, (proxy, method, args) -> {
                    if (method.getName().equals("addEntities")) {
                        inserted.addAll(java.util.Arrays.asList((Object[]) args[0]));
                    } else if (method.getName().equals("addEntity")) inserted.add(args[0]);
                    else throw new AssertionError("Unexpected operation " + method.getName());
                    return null;
                });
        var drops = new DropRedirector(delegate, new VeinTraversal.Position(-7, 22, 9), itemType, transformType);
        drops.addEntities(new com.hypixel.hytale.component.Holder[] {item, other}, com.hypixel.hytale.component.AddReason.SPAWN);
        check(transform.getPosition().equals(new org.joml.Vector3d(-6.5, 22.5, 9.5)), "Drops appear at initial block center, including negative coordinates");
        check(otherTransform.getPosition().equals(new org.joml.Vector3d(100, 30, 100)), "Non-item entities keep their position");
        check(item.getComponent(itemType).getItemStack() == stack && stack.getQuantity() == 3, "Preserve native drop item, quantity and metadata");
        check(inserted.size() == 2 && inserted.getFirst() == item, "Forward original holders once without recreating drops");
        inserted.clear();
        drops.addEntity(item, com.hypixel.hytale.component.AddReason.SPAWN);
        check(inserted.size() == 1, "Single-entity drops use same redirection");
    }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}

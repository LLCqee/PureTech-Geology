package tech.geology.content;

import net.minecraft.core.registries.Registries;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import tech.geology.GeologyMod;

public final class GeologyContent {
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(GeologyMod.MOD_ID);
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(GeologyMod.MOD_ID);
    private static final DeferredRegister<CreativeModeTab> TABS =
        DeferredRegister.create(Registries.CREATIVE_MODE_TAB, GeologyMod.MOD_ID);

    public static final DeferredBlock<Block> SHALE = naturalBlock("shale", Blocks.STONE);
    public static final DeferredBlock<Block> GNEISS = naturalBlock("gneiss", Blocks.STONE);
    public static final DeferredBlock<Block> GABBRO = naturalBlock("gabbro", Blocks.STONE);
    public static final DeferredBlock<Block> SILTSTONE = naturalBlock("siltstone", Blocks.STONE);
    public static final DeferredBlock<Block> CONGLOMERATE = naturalBlock("conglomerate", Blocks.STONE);
    public static final DeferredBlock<Block> PEAT = naturalBlock("peat", Blocks.MUD);
    public static final DeferredBlock<Block> HEMATITE = naturalBlock("hematite", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> MAGNETITE = naturalBlock("magnetite", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> CHALCOPYRITE = naturalBlock("chalcopyrite", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> SPHALERITE = naturalBlock("sphalerite", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> GALENA = naturalBlock("galena", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> BITUMINOUS_COAL = naturalBlock("bituminous_coal", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> REDSTONE_SANDSTONE = naturalBlock("redstone_sandstone", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> URANINITE = naturalBlock("uraninite", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> PENTLANDITE = naturalBlock("pentlandite", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> PERIDOTITE = naturalBlock("peridotite", Blocks.STONE);
    public static final DeferredBlock<Block> SLATE = naturalBlock("slate", Blocks.STONE);
    public static final DeferredBlock<Block> MARBLE = naturalBlock("marble", Blocks.STONE);
    public static final DeferredBlock<Block> QUARTZITE = naturalBlock("quartzite", Blocks.STONE);
    public static final DeferredBlock<Block> VEIN_QUARTZ = naturalBlock("vein_quartz", Blocks.NETHER_QUARTZ_ORE);
    public static final DeferredBlock<Block> GOETHITE = naturalBlock("goethite", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> PYRITE = naturalBlock("pyrite", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> MALACHITE = naturalBlock("malachite", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> SMITHSONITE = naturalBlock("smithsonite", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> NATIVE_GOLD = naturalBlock("native_gold", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> CASSITERITE = naturalBlock("cassiterite", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> SCHEELITE = naturalBlock("scheelite", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> CHROMITE = naturalBlock("chromite", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> GIBBSITE = naturalBlock("gibbsite", Blocks.STONE);
    public static final DeferredBlock<Block> SPODUMENE = naturalBlock("spodumene", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> GYPSUM = naturalBlock("gypsum", Blocks.STONE);
    public static final DeferredBlock<Block> HALITE = naturalBlock("halite", Blocks.STONE);
    public static final DeferredBlock<Block> FLUORITE = naturalBlock("fluorite", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> GRAPHITE = naturalBlock("graphite", Blocks.STONE);
    public static final DeferredBlock<Block> LIGNITE = naturalBlock("lignite", Blocks.COAL_ORE);
    public static final DeferredBlock<MineralCarrierBlock> MINERALIZED_GRAVEL = carrierBlock("mineralized_gravel", Blocks.GRAVEL);
    public static final DeferredBlock<MineralCarrierBlock> MINERALIZED_ROCK = carrierBlock("mineralized_rock", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> LAPIS_MARBLE = naturalBlock("lapis_marble", Blocks.IRON_ORE);
    public static final DeferredBlock<Block> STRATA_SANDSTONE = naturalBlock("strata_sandstone", Blocks.SANDSTONE);

    public static final DeferredItem<Item> RAW_HEMATITE = ITEMS.registerSimpleItem("raw_hematite");
    public static final DeferredItem<Item> RAW_MAGNETITE = ITEMS.registerSimpleItem("raw_magnetite");
    public static final DeferredItem<Item> RAW_CHALCOPYRITE = ITEMS.registerSimpleItem("raw_chalcopyrite");
    public static final DeferredItem<Item> RAW_SPHALERITE = ITEMS.registerSimpleItem("raw_sphalerite");
    public static final DeferredItem<Item> RAW_GALENA = ITEMS.registerSimpleItem("raw_galena");
    public static final DeferredItem<Item> RAW_URANINITE = ITEMS.registerSimpleItem("raw_uraninite");
    public static final DeferredItem<Item> RAW_PENTLANDITE = ITEMS.registerSimpleItem("raw_pentlandite");
    public static final DeferredItem<Item> RAW_GOETHITE = ITEMS.registerSimpleItem("raw_goethite");
    public static final DeferredItem<Item> RAW_PYRITE = ITEMS.registerSimpleItem("raw_pyrite");
    public static final DeferredItem<Item> RAW_MALACHITE = ITEMS.registerSimpleItem("raw_malachite");
    public static final DeferredItem<Item> RAW_SMITHSONITE = ITEMS.registerSimpleItem("raw_smithsonite");
    public static final DeferredItem<Item> RAW_NATIVE_GOLD = ITEMS.registerSimpleItem("raw_native_gold");
    public static final DeferredItem<Item> RAW_CASSITERITE = ITEMS.registerSimpleItem("raw_cassiterite");
    public static final DeferredItem<Item> RAW_SCHEELITE = ITEMS.registerSimpleItem("raw_scheelite");
    public static final DeferredItem<Item> RAW_CHROMITE = ITEMS.registerSimpleItem("raw_chromite");
    public static final DeferredItem<Item> RAW_GIBBSITE = ITEMS.registerSimpleItem("raw_gibbsite");
    public static final DeferredItem<Item> RAW_SPODUMENE = ITEMS.registerSimpleItem("raw_spodumene");
    public static final DeferredItem<Item> RAW_GYPSUM = ITEMS.registerSimpleItem("raw_gypsum");
    public static final DeferredItem<Item> RAW_HALITE = ITEMS.registerSimpleItem("raw_halite");
    public static final DeferredItem<Item> RAW_FLUORITE = ITEMS.registerSimpleItem("raw_fluorite");
    public static final DeferredItem<Item> RAW_GRAPHITE = ITEMS.registerSimpleItem("raw_graphite");
    public static final DeferredItem<Item> RAW_MOLYBDENITE = ITEMS.registerSimpleItem("raw_molybdenite");
    public static final DeferredItem<Item> RAW_ILMENITE = ITEMS.registerSimpleItem("raw_ilmenite");
    public static final DeferredItem<Item> RAW_MONAZITE = ITEMS.registerSimpleItem("raw_monazite");
    public static final DeferredItem<Item> RAW_XENOTIME = ITEMS.registerSimpleItem("raw_xenotime");
    public static final DeferredItem<Item> RAW_ZIRCON = ITEMS.registerSimpleItem("raw_zircon");
    public static final DeferredItem<Item> RAW_APATITE = ITEMS.registerSimpleItem("raw_apatite");
    public static final DeferredItem<Item> CHUNK_SLICER = ITEMS.register("chunk_slicer", ChunkSlicerItem::new);

    static {
        TABS.register("geology", () -> CreativeModeTab.builder()
            .title(Component.translatable("itemGroup.tech_geology.geology"))
            .icon(() -> new ItemStack(GNEISS.get()))
            .displayItems((parameters, output) -> {
                ITEMS.getEntries().forEach(item -> output.accept(item.get()));
                addCarrierSamples(output, MINERALIZED_GRAVEL.get());
                addCarrierSamples(output, MINERALIZED_ROCK.get());
            })
            .build());
    }

    private GeologyContent() {}

    private static DeferredBlock<Block> naturalBlock(String name, Block template) {
        DeferredBlock<Block> block = BLOCKS.registerSimpleBlock(name, BlockBehaviour.Properties.ofFullCopy(template));
        ITEMS.registerSimpleBlockItem(block);
        return block;
    }

    private static DeferredBlock<MineralCarrierBlock> carrierBlock(String name, Block template) {
        var properties = BlockBehaviour.Properties.ofFullCopy(template).requiresCorrectToolForDrops();
        var block = BLOCKS.registerBlock(name, MineralCarrierBlock::new, properties);
        ITEMS.registerSimpleBlockItem(block);
        return block;
    }

    private static void addCarrierSamples(CreativeModeTab.Output output, MineralCarrierBlock block) {
        for (int assay : MineralCarrierBlock.ASSAY.getPossibleValues()) {
            ItemStack sample = new ItemStack(block);
            sample.set(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY.with(MineralCarrierBlock.ASSAY, assay));
            sample.set(DataComponents.ITEM_NAME, Component.translatable(block.getDescriptionId() + ".assay." + assay));
            output.accept(sample);
        }
    }

    public static void register(IEventBus modBus) {
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        TABS.register(modBus);
    }
}

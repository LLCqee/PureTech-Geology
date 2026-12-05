package tech.geology.content;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.IntegerProperty;

public final class MineralCarrierBlock extends Block {
    public static final IntegerProperty ASSAY = IntegerProperty.create("assay", 0, 2);

    public MineralCarrierBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(ASSAY, 0));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(ASSAY);
    }
}

package com.orangevillager61.emeraldcapitalism.scenario;

import com.orangevillager61.emeraldcapitalism.entity.ai.FarmerWorkBehavior;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code farmer_crops}: one farmer harvests and replants a field of mature wheat and restores
 * trampled farmland, optionally interrupted by a hostile partway. The field lies in the far corner
 * of the pen from the composter, so the work is village work reached by a real walk. Callers:
 * {@link ScenarioRunner} for {@code /ecapscenario} and for the automated standing check.
 */
final class FarmerScene extends PenScene {

    static final String CROPS_ID = "farmer_crops";
    private static final BlockPos COMPOSTER = new BlockPos(1, 1, 1);
    private static final BlockPos SPAWN = new BlockPos(3, 1, 3);
    private static final BlockPos HOSTILE = new BlockPos(9, 1, 12);
    private static final int CROP_COUNT = 6;
    private static final int TRAMPLED_COUNT = 3;
    private static final int LIMIT = 3_600;

    /** Farmland blocks with wheat above them, as offsets from the scene's origin. */
    private final List<BlockPos> crops = new ArrayList<>();
    private final List<BlockPos> trampled = new ArrayList<>();
    private final Villager farmer;

    FarmerScene(ServerLevel level, BlockPos origin) {
        super(CROPS_ID, level, origin);
        place(COMPOSTER, Blocks.COMPOSTER);
        for (int index = 0; index < CROP_COUNT; index++) {
            BlockPos field = new BlockPos(10 + index, 1, 14);
            place(field, Blocks.FARMLAND);
            level.setBlock(at(field.above()), Blocks.WHEAT.defaultBlockState()
                    .setValue(CropBlock.AGE, CropBlock.MAX_AGE), 3);
            crops.add(field.above());
        }
        for (int index = 0; index < TRAMPLED_COUNT; index++) {
            BlockPos field = new BlockPos(10 + index, 1, 16);
            place(field, Blocks.FARMLAND);
            trampled.add(field);
        }
        // Indexes the mature crops and the farmland, as a world load does.
        village.fullScan(level);
        village.setFarmlandRepairEnabled(true);
        for (BlockPos field : trampled) {
            place(field, Blocks.DIRT);
            village.addToRepairQueue(at(field));
        }
        farmer = spawnActor("farmer", VillagerProfession.FARMER, SPAWN);
        farmer.getInventory().addItem(new ItemStack(Items.WHEAT_SEEDS, CROP_COUNT));

        check("midway", LIMIT, 1, () -> matureCount() <= CROP_COUNT / 2);
        check("harvested", LIMIT, 1, () -> matureCount() == 0);
        check("replanted", LIMIT, 1, () -> matureCount() == 0 && plantedCount() == CROP_COUNT);
        check("repaired", LIMIT, 1, () -> trampled.stream()
                .allMatch(field -> level.getBlockState(at(field)).is(Blocks.FARMLAND)));
        check("drained", LIMIT, 1, () -> village.getMatureCropWorkQueue().isEmpty()
                && village.getRepairQueue().isEmpty()
                && village.getClaimedMatureCropPositions().isEmpty()
                && village.getClaimedPositions().isEmpty()
                && village.getWorkCellLeasedTo(farmer.getUUID()) == null);
        check("panic", 200, 1, () -> panicking(farmer));
        startsOnRelease("midway", "harvested", "replanted", "repaired", "drained");
    }

    private int matureCount() {
        int count = 0;
        for (BlockPos crop : crops) {
            BlockState state = level.getBlockState(at(crop));
            if (state.is(Blocks.WHEAT) && state.getValue(CropBlock.AGE) >= CropBlock.MAX_AGE) {
                count++;
            }
        }
        return count;
    }

    private int plantedCount() {
        int count = 0;
        for (BlockPos crop : crops) {
            if (level.getBlockState(at(crop)).is(Blocks.WHEAT)) {
                count++;
            }
        }
        return count;
    }

    @Override
    public List<String> actions() {
        return List.of("panic", "calm");
    }

    @Override
    protected String perform(String actionId) {
        String message;
        if ("panic".equals(actionId)) {
            message = showHostile(HOSTILE) + "; watching for the farmer to panic";
            begin("panic");
        } else {
            removeHostile();
            message = "the pillager is gone; watching for the farmer to finish the field";
        }
        // Restarting gives the job its full time again from the interruption.
        begin("harvested");
        begin("replanted");
        begin("repaired");
        begin("drained");
        return message;
    }

    @Override
    protected String describe(Villager villager) {
        String task = villager.getBrain().getRunningBehaviors().stream()
                .filter(FarmerWorkBehavior.class::isInstance)
                .map(FarmerWorkBehavior.class::cast)
                .findFirst()
                .map(work -> work.taskStage() + " lastInterruption=" + work.lastInterruption()
                        + " item=" + work.currentItem())
                .orElse("not running");
        return format("task", task, "seeds", villager.getInventory().countItem(Items.WHEAT_SEEDS),
                "wheat", villager.getInventory().countItem(Items.WHEAT),
                "bread", villager.getInventory().countItem(Items.BREAD));
    }

    @Override
    protected List<String> totals() {
        return List.of("mature " + matureCount() + "/" + CROP_COUNT + ", planted " + plantedCount()
                + ", mature queue " + village.getMatureCropWorkQueue().size()
                + ", repair queue " + village.getRepairQueue().size());
    }
}

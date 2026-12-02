package com.orangevillager61.emeraldcapitalism.scenario;

import com.orangevillager61.emeraldcapitalism.entity.ai.FarmerWorkBehavior;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;

/**
 * The farmer scenes. {@code farmer_crops}: one farmer harvests and replants a field of mature
 * wheat and restores trampled farmland. {@code farmer_pumpkins}: the farmer harvests attached
 * pumpkins, leaves a loose one alone, and bakes its wheat into bread. {@code farmer_mixed_work}:
 * all of it at once. The work lies in the far side of the pen from the composter, so it is village
 * work reached by a real walk; a hostile can interrupt it. Callers: {@link ScenarioRunner} for
 * {@code /ecapscenario} and for the automated standing check.
 */
final class FarmerScene extends PenScene {

    static final String CROPS_ID = "farmer_crops";
    static final String PUMPKINS_ID = "farmer_pumpkins";
    static final String MIXED_ID = "farmer_mixed_work";
    private static final BlockPos COMPOSTER = new BlockPos(1, 1, 1);
    private static final BlockPos SPAWN = new BlockPos(3, 1, 3);
    private static final BlockPos HOSTILE = new BlockPos(9, 1, 12);
    private static final BlockPos LOOSE_PUMPKIN = new BlockPos(17, 1, 4);
    private static final int CROP_COUNT = 6;
    private static final int TRAMPLED_COUNT = 3;
    private static final int PUMPKIN_COUNT = 3;
    private static final int WHEAT_FOR_BREAD = 9;
    private static final int LIMIT = 3_600;

    private final boolean cropWork;
    private final boolean pumpkinWork;
    /** Farmland blocks with wheat above them, as offsets from the scene's origin. */
    private final List<BlockPos> crops = new ArrayList<>();
    private final List<BlockPos> trampled = new ArrayList<>();
    private final List<BlockPos> pumpkins = new ArrayList<>();
    private final Villager farmer;

    FarmerScene(String id, ServerLevel level, BlockPos origin) {
        super(id, level, origin);
        cropWork = !PUMPKINS_ID.equals(id);
        pumpkinWork = !CROPS_ID.equals(id);
        place(COMPOSTER, Blocks.COMPOSTER);
        if (cropWork) {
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
        }
        if (pumpkinWork) {
            for (int index = 0; index < PUMPKIN_COUNT; index++) {
                BlockPos pumpkin = new BlockPos(10 + index * 2, 1, 8);
                BlockPos stem = pumpkin.south();
                place(stem.below(), Blocks.FARMLAND);
                level.setBlock(at(stem), Blocks.ATTACHED_PUMPKIN_STEM.defaultBlockState()
                        .setValue(HorizontalDirectionalBlock.FACING, Direction.NORTH), 3);
                place(pumpkin, Blocks.PUMPKIN);
                pumpkins.add(pumpkin);
            }
            // A pumpkin with no stem is decoration: nothing may ever queue or take it.
            place(LOOSE_PUMPKIN, Blocks.PUMPKIN);
        }
        // Indexes the mature crops and the farmland, as a world load does, and sweeps the
        // chunk for attached pumpkins.
        village.fullScan(level);
        village.farmWork().discoverAttachedPumpkins(level, 64, level.getGameTime());
        village.setFarmlandRepairEnabled(true);
        for (BlockPos field : trampled) {
            place(field, Blocks.DIRT);
            village.addToRepairQueue(at(field));
        }
        farmer = spawnActor("farmer", VillagerProfession.FARMER, SPAWN);
        if (cropWork) {
            farmer.getInventory().addItem(new ItemStack(Items.WHEAT_SEEDS, CROP_COUNT));
        }
        if (pumpkinWork) {
            farmer.getInventory().addItem(new ItemStack(Items.WHEAT, WHEAT_FOR_BREAD));
        }

        List<String> finished = new ArrayList<>();
        if (cropWork) {
            check("midway", LIMIT, 1, () -> matureCount() <= CROP_COUNT / 2);
            check("harvested", LIMIT, 1, () -> matureCount() == 0);
            check("replanted", LIMIT, 1, () -> matureCount() == 0 && plantedCount() == CROP_COUNT);
            check("repaired", LIMIT, 1, () -> trampled.stream()
                    .allMatch(field -> level.getBlockState(at(field)).is(Blocks.FARMLAND)));
            finished.addAll(List.of("midway", "harvested", "replanted", "repaired"));
        }
        if (pumpkinWork) {
            if (!cropWork) {
                check("midway", LIMIT, 1, () -> pumpkinsLeft() <= PUMPKIN_COUNT / 2);
                finished.add("midway");
            }
            check("pumpkins", LIMIT, 1, () -> pumpkinsLeft() == 0
                    && farmer.getInventory().countItem(Items.PUMPKIN) == PUMPKIN_COUNT);
            // The farmer may eat some of the bread meanwhile, and the harvest adds wheat of its own;
            // what matters is that every complete set of three was baked.
            check("bread", LIMIT, 1, () -> completeSetsLeft() == 0
                    && farmer.getInventory().countItem(Items.BREAD) > 0);
            check("loose", LIMIT, 1, () -> level.getBlockState(at(LOOSE_PUMPKIN)).is(Blocks.PUMPKIN));
            finished.addAll(List.of("pumpkins", "bread", "loose"));
        }
        check("drained", LIMIT, 1, () -> village.getMatureCropWorkQueue().isEmpty()
                && village.getRepairQueue().isEmpty()
                && village.farmWork().getAttachedPumpkinWork().isEmpty()
                && village.getClaimedMatureCropPositions().isEmpty()
                && village.getClaimedPositions().isEmpty()
                && village.farmWork().getClaimedPumpkinPositions().isEmpty()
                && village.getWorkCellLeasedTo(farmer.getUUID()) == null
                // The baking is the last of the work: it follows the harvest by up to one check.
                && (!pumpkinWork || completeSetsLeft() == 0));
        check("panic", 200, 1, () -> panicking(farmer));
        finished.add("drained");
        startsOnRelease(finished.toArray(String[]::new));
    }

    private int completeSetsLeft() {
        return farmer.getInventory().countItem(Items.WHEAT) / 3;
    }

    private int pumpkinsLeft() {
        int count = 0;
        for (BlockPos pumpkin : pumpkins) {
            if (level.getBlockState(at(pumpkin)).is(Blocks.PUMPKIN)) {
                count++;
            }
        }
        return count;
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
            message = "the pillager is gone; watching for the farmer to finish the work";
        }
        // Restarting gives the job its full time again from the interruption.
        if (cropWork) {
            begin("harvested");
            begin("replanted");
            begin("repaired");
        }
        if (pumpkinWork) {
            begin("pumpkins");
            begin("bread");
        }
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
                "bread", villager.getInventory().countItem(Items.BREAD),
                "pumpkins", villager.getInventory().countItem(Items.PUMPKIN));
    }

    @Override
    protected List<String> totals() {
        return List.of("mature " + matureCount() + "/" + crops.size() + ", planted " + plantedCount()
                + ", mature queue " + village.getMatureCropWorkQueue().size()
                + ", repair queue " + village.getRepairQueue().size()
                + ", pumpkins left " + pumpkinsLeft() + "/" + pumpkins.size()
                + ", pumpkin queue " + village.farmWork().getAttachedPumpkinWork().size());
    }
}

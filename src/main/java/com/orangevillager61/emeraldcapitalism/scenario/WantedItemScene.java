package com.orangevillager61.emeraldcapitalism.scenario;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code wanted_items_manual}: one walled cell per case. Villagers stand in them until an action
 * drops the items, so vanilla's own wanted-item behavior does every step: near and around lit
 * campfires it must be picked up; rejected, full-inventory and out-of-reach items must stay. The
 * farmer's cell is used after the farmer has restored its trampled farmland. Callers:
 * {@link ScenarioRunner} for {@code /ecapscenario} and for the automated standing check.
 */
final class WantedItemScene extends PenScene {

    static final String ID = "wanted_items_manual";
    private static final int LIMIT = 2_400;
    /** Observations, one second apart, that an item which must stay has to survive. */
    private static final int LEFT_ALONE_SAMPLES = 20;

    private static final BlockPos NEAR = new BlockPos(2, 1, 3);
    private static final BlockPos NEAR_ITEM = new BlockPos(5, 1, 3);
    private static final BlockPos PATH = new BlockPos(9, 1, 3);
    private static final BlockPos PATH_ITEM = new BlockPos(12, 1, 3);
    private static final BlockPos REJECTED = new BlockPos(2, 1, 9);
    private static final BlockPos REJECTED_DIRT = new BlockPos(5, 1, 8);
    private static final BlockPos REJECTED_STONE = new BlockPos(5, 1, 10);
    private static final BlockPos FULL = new BlockPos(9, 1, 9);
    private static final BlockPos FULL_ITEM = new BlockPos(12, 1, 9);
    private static final BlockPos UNREACHABLE = new BlockPos(2, 1, 15);
    private static final BlockPos PILLAR = new BlockPos(5, 1, 15);
    private static final BlockPos FARMER = new BlockPos(9, 1, 15);
    private static final BlockPos COMPOSTER = new BlockPos(9, 1, 14);
    private static final BlockPos TRAMPLED = new BlockPos(11, 1, 16);
    private static final BlockPos FARMER_ITEM = new BlockPos(12, 1, 15);

    private final Villager near;
    private final Villager path;
    private final Villager rejected;
    private final Villager full;
    private final Villager unreachable;
    private final Villager farmer;
    private final List<ItemEntity> mustStay = new ArrayList<>();
    private ItemEntity unreachableItem;
    private ItemEntity farmerItem;

    WantedItemScene(ServerLevel level, BlockPos origin) {
        super(ID, level, origin);
        for (BlockPos cell : List.of(new BlockPos(2, 1, 2), new BlockPos(9, 1, 2), new BlockPos(2, 1, 8),
                new BlockPos(9, 1, 8), new BlockPos(2, 1, 14), new BlockPos(9, 1, 14))) {
            wall(cell);
        }
        // The straight line to the item is blocked, but it stays in sight; the gap is at the far side.
        place(new BlockPos(10, 1, 2), Blocks.CAMPFIRE);
        place(new BlockPos(10, 1, 3), Blocks.CAMPFIRE);
        place(PILLAR, Blocks.STONE);
        place(PILLAR.above(), Blocks.STONE);
        place(COMPOSTER, Blocks.COMPOSTER);
        place(TRAMPLED, Blocks.FARMLAND);
        village.fullScan(level);
        village.setFarmlandRepairEnabled(true);
        place(TRAMPLED, Blocks.DIRT);
        village.addToRepairQueue(at(TRAMPLED));

        near = spawnActor("near", VillagerProfession.NONE, NEAR);
        path = spawnActor("path", VillagerProfession.NONE, PATH);
        rejected = spawnActor("rejected", VillagerProfession.NONE, REJECTED);
        full = spawnActor("full", VillagerProfession.NONE, FULL);
        for (int slot = 0; slot < full.getInventory().getContainerSize(); slot++) {
            full.getInventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
        }
        unreachable = spawnActor("unreachable", VillagerProfession.NONE, UNREACHABLE);
        farmer = spawnActor("farmer", VillagerProfession.FARMER, FARMER);

        check("ready", 200, 1, () -> true);
        check("repaired", LIMIT, 1, () -> farmerWorkDone());
        check("near", LIMIT, 1, () -> near.getInventory().countItem(Items.BREAD) == 1);
        check("path", LIMIT, 1, () -> path.getInventory().countItem(Items.BREAD) == 1);
        check("rejected", LIMIT, LEFT_ALONE_SAMPLES, () -> mustStay.stream().allMatch(ItemEntity::isAlive)
                && rejected.getInventory().isEmpty());
        check("full", LIMIT, LEFT_ALONE_SAMPLES, () -> mustStay.stream().allMatch(ItemEntity::isAlive)
                && full.getInventory().countItem(Items.BREAD) == 0);
        check("unreachable", LIMIT, LEFT_ALONE_SAMPLES, () -> unreachableItem.isAlive()
                && unreachable.getInventory().countItem(Items.BREAD) == 0);
        check("farmer", LIMIT, 1, () -> !farmerItem.isAlive());
        startsOnRelease("ready", "repaired");
    }

    /**
     * Three-high glass around a four by three floor, starting at {@code corner}: from the farmer's
     * composter a villager can get over two.
     */
    private void wall(BlockPos corner) {
        for (int x = -1; x <= 4; x++) {
            for (int z = -1; z <= 3; z++) {
                if (x == -1 || x == 4 || z == -1 || z == 3) {
                    for (int y = 0; y < 3; y++) {
                        place(corner.offset(x, y, z), Blocks.GLASS);
                    }
                }
            }
        }
    }

    private boolean farmerWorkDone() {
        return level.getBlockState(at(TRAMPLED)).is(Blocks.FARMLAND)
                && village.getRepairQueue().isEmpty()
                && village.getClaimedPositions().isEmpty()
                && village.getWorkCellLeasedTo(farmer.getUUID()) == null;
    }

    private ItemEntity drop(BlockPos local, Item item) {
        BlockPos pos = at(local);
        ItemEntity entity = new ItemEntity(level, pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D,
                new ItemStack(item), 0.0D, 0.0D, 0.0D);
        entity.setNoPickUpDelay();
        level.addFreshEntity(entity);
        return entity;
    }

    @Override
    public List<String> actions() {
        return List.of("drop", "drop_farmer");
    }

    @Override
    protected String perform(String actionId) {
        if ("drop_farmer".equals(actionId)) {
            if (!farmerWorkDone()) {
                return "the farmer is still working; wait for repaired to pass";
            }
            if (farmerItem != null) {
                return "the farmer's seeds are already dropped";
            }
            farmerItem = drop(FARMER_ITEM, Items.WHEAT_SEEDS);
            begin("farmer");
            return "wheat seeds dropped beside the farmer";
        }
        if (unreachableItem != null) {
            return "the items are already dropped";
        }
        drop(NEAR_ITEM, Items.BREAD);
        drop(PATH_ITEM, Items.BREAD);
        mustStay.add(drop(REJECTED_DIRT, Items.DIRT));
        mustStay.add(drop(REJECTED_STONE, Items.COBBLESTONE));
        mustStay.add(drop(FULL_ITEM, Items.BREAD));
        unreachableItem = drop(PILLAR.above(2), Items.BREAD);
        for (String name : List.of("near", "path", "rejected", "full", "unreachable")) {
            begin(name);
        }
        return "bread dropped for near, path, full and unreachable; dirt and cobblestone for rejected";
    }

    @Override
    protected String describe(Villager villager) {
        return format("bread", villager.getInventory().countItem(Items.BREAD),
                "seeds", villager.getInventory().countItem(Items.WHEAT_SEEDS),
                "sensesItem", villager.getBrain().hasMemoryValue(MemoryModuleType.NEAREST_VISIBLE_WANTED_ITEM));
    }

    @Override
    protected List<String> totals() {
        return List.of("items on the floor " + droppedItems().size());
    }
}

package com.orangevillager61.emeraldcapitalism.scenario;

import com.orangevillager61.emeraldcapitalism.attachments.EmeraldCapitalismAttachments;
import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.world.forestry.FurnacePool;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.List;

/**
 * {@code lumberjack_shared_furnace}: three lumberjacks, each with a batch of logs, share one
 * lumbermill furnace, which can be removed and put back. Callers: {@link ScenarioRunner} for
 * {@code /ecapscenario} and for the automated standing check.
 */
final class LumberjackFurnaceScene extends LumberjackScene {

    static final String ID = "lumberjack_shared_furnace";
    private static final BlockPos FURNACE = new BlockPos(10, 1, 7);
    private static final List<BlockPos> SAWMILLS = List.of(
            new BlockPos(4, 1, 2), new BlockPos(10, 1, 2), new BlockPos(16, 1, 2));
    private static final int BATCH = 8;

    private final BoundingBox footprint;

    LumberjackFurnaceScene(ServerLevel level, BlockPos origin) {
        super(ID, level, origin);
        BlockPos min = at(new BlockPos(1, 0, 1));
        BlockPos max = at(new BlockPos(SIZE - 2, 3, 9));
        footprint = new BoundingBox(min.getX(), min.getY(), min.getZ(), max.getX(), max.getY(), max.getZ());
        VillageRegistryData.get(level).addLumbermillFootprint(footprint);
        placeFurnace();
        for (int index = 0; index < SAWMILLS.size(); index++) {
            place(SAWMILLS.get(index), ECAPBlocks.SAWMILL.get());
            Villager lumberjack = spawnActor("lumberjack" + (index + 1),
                    ECAPVillagerProfessions.LUMBERJACK.get(), SAWMILLS.get(index).south(2));
            lumberjack.getInventory().addItem(new ItemStack(Items.OAK_LOG, BATCH));
            lumberjack.getInventory().addItem(new ItemStack(Items.CHARCOAL));
            lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).setCharcoalQuota(BATCH);
        }

        // A second holder at any time fails this checkpoint for the rest of the run.
        check("claimed", 1_200, 1, () -> holders() == 1);
        check("all_batches", 9_000, 1, () -> actors().stream()
                .allMatch(actor -> charcoal(actor.villager()) >= BATCH && logs(actor.villager()) == 0));
        check("removed", 2_400, 1, () -> pool().furnaces().isEmpty() && holders() == 0);
        check("recovered", 3_000, 1, () -> holders() == 1);
        startsOnRelease("claimed", "all_batches");
    }

    private void placeFurnace() {
        place(FURNACE, Blocks.FURNACE);
        village.acceptFurnaceSighting(level, at(FURNACE));
    }

    private FurnacePool pool() {
        return village.getFurnacePool(level.getGameTime());
    }

    private long holders() {
        FurnacePool pool = pool();
        return actors().stream().filter(actor -> pool.claimOf(actor.villager().getUUID()).isPresent()).count();
    }

    @Override
    protected void watch() {
        if (holders() > 1) {
            violate("claimed", "more than one lumberjack held the one furnace");
        }
    }

    @Override
    public List<String> actions() {
        return List.of("remove_furnace", "restore_furnace");
    }

    @Override
    protected String perform(String actionId) {
        if ("remove_furnace".equals(actionId)) {
            if (holders() == 0) {
                return "no lumberjack has claimed the furnace yet; wait for claimed PASS";
            }
            level.removeBlock(at(FURNACE), false);
            // The batch inside is lost with the furnace, so every batch can no longer finish.
            cancel("all_batches");
            cancel("recovered");
            begin("removed");
            return "the furnace is gone; watching for its claim to be dropped";
        }
        placeFurnace();
        begin("recovered");
        return "the furnace is back; watching for a lumberjack to claim it";
    }

    @Override
    protected List<String> totals() {
        int heldLogs = actors().stream().mapToInt(actor -> logs(actor.villager())).sum();
        int heldCharcoal = actors().stream().mapToInt(actor -> charcoal(actor.villager())).sum();
        String furnace = level.getBlockEntity(at(FURNACE)) instanceof FurnaceBlockEntity entity
                ? "input " + entity.getItem(0).getCount() + ", fuel " + entity.getItem(1).getCount()
                + ", output " + entity.getItem(2).getCount()
                : "missing";
        int dropped = droppedItems().stream().mapToInt(item -> item.getItem().getCount()).sum();
        return List.of("held logs " + heldLogs + ", charcoal " + heldCharcoal + "; furnace " + furnace
                + "; dropped items " + dropped + "; holders " + holders() + ", queue " + pool().queueOrder().size());
    }

    @Override
    protected String describe(Villager villager) {
        return super.describe(villager)
                + format("furnaceClaim", pool().claimOf(villager.getUUID()).isPresent());
    }

    @Override
    protected void removeRecords(VillageRegistryData registry) {
        registry.removeScenarioLumbermillFootprint(footprint);
    }
}

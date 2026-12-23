package com.orangevillager61.emeraldcapitalism.scenario;

import com.orangevillager61.emeraldcapitalism.block.BankBlock;
import com.orangevillager61.emeraldcapitalism.block.entity.BankBlockEntity;
import com.orangevillager61.emeraldcapitalism.block.entity.EmeraldChestBlockEntity;
import com.orangevillager61.emeraldcapitalism.entity.ai.ActiveVillagerTasks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * {@code mayor_door_repair}: a mayor fetches planks from the village bank, rebuilds the one
 * missing door, and releases its claim. Callers: {@link ScenarioRunner} for {@code /ecapscenario}
 * and for the automated standing check.
 */
final class MayorDoorRepairScene extends PenScene {

    static final String ID = "mayor_door_repair";
    private static final BlockPos BANK = new BlockPos(5, 1, 6);
    private static final BlockPos CHEST = new BlockPos(5, 1, 7);
    private static final BlockPos DOOR = new BlockPos(14, 1, 9);
    private static final BlockPos SPAWN = new BlockPos(9, 1, 9);
    private static final BlockPos MANAGER = new BlockPos(9, 1, 12);
    private static final int PLANKS = 12;

    private final Villager mayor;

    MayorDoorRepairScene(ServerLevel level, BlockPos origin) {
        super(ID, level, origin);
        level.setBlock(at(BANK), ECAPBlocks.BANK.get().defaultBlockState()
                .setValue(BankBlock.FACING, Direction.EAST), Block.UPDATE_ALL);
        place(CHEST, ECAPBlocks.EMERALD_CHEST.get());
        VillageRegistryData.get(level).registerBankPosition(villageId, at(BANK));
        if (level.getBlockEntity(at(BANK)) instanceof BankBlockEntity bank) {
            bank.setVillageId(villageId);
        }
        if (level.getBlockEntity(at(CHEST)) instanceof EmeraldChestBlockEntity chest) {
            chest.setItem(0, new ItemStack(Items.OAK_PLANKS, PLANKS));
        }
        // A short wall with a doorway; the door is remembered but missing.
        for (int dz = -2; dz <= 2; dz++) {
            if (dz != 0) {
                place(DOOR.offset(0, 0, dz), Blocks.STONE);
                place(DOOR.offset(0, 1, dz), Blocks.STONE);
            }
        }
        village.addDoor(at(DOOR), Blocks.OAK_DOOR.defaultBlockState()
                .setValue(DoorBlock.FACING, Direction.WEST)
                .setValue(DoorBlock.HINGE, DoorHingeSide.LEFT));
        village.markDoorMissing(at(DOOR));
        mayor = spawnActor("mayor", ECAPVillagerProfessions.MAYOR.get(), SPAWN);
        employAsMayor(mayor, MANAGER);

        check("repaired", 2_400, 1, this::doorStands);
        check("released", 2_400, 1, () -> doorStands() && village.getClaimedDoorPositions().isEmpty()
                && mayor.getInventory().countItem(Items.OAK_DOOR) == 0 && !repairing());
        startsOnRelease("repaired", "released");
    }

    private boolean doorStands() {
        BlockState lower = level.getBlockState(at(DOOR));
        return lower.is(Blocks.OAK_DOOR) && level.getBlockState(at(DOOR).above()).is(Blocks.OAK_DOOR)
                && !village.getMissingDoorRegistry().contains(at(DOOR));
    }

    private boolean repairing() {
        Set<VillagerTask> tasks = EnumSet.noneOf(VillagerTask.class);
        ActiveVillagerTasks.collect(mayor, tasks);
        return tasks.contains(VillagerTask.FETCHING_DOOR_SUPPLIES) || tasks.contains(VillagerTask.REPAIRING_DOOR);
    }

    @Override
    public List<String> actions() {
        return List.of();
    }

    @Override
    protected String perform(String actionId) {
        throw new IllegalStateException("the scene has no actions");
    }

    @Override
    protected String describe(Villager villager) {
        return format("repairing", repairing(), "doorClaims", village.getClaimedDoorPositions().size(),
                "doors", villager.getInventory().countItem(Items.OAK_DOOR));
    }

    @Override
    protected void removeRecords(VillageRegistryData registry) {
        registry.deregisterBankPosition(villageId, at(BANK));
    }
}

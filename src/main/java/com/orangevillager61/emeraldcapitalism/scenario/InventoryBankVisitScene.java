package com.orangevillager61.emeraldcapitalism.scenario;

import com.orangevillager61.emeraldcapitalism.block.BankBlock;
import com.orangevillager61.emeraldcapitalism.block.entity.BankBlockEntity;
import com.orangevillager61.emeraldcapitalism.block.entity.EmeraldChestBlockEntity;
import com.orangevillager61.emeraldcapitalism.entity.ai.ActiveVillagerTasks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.world.bank.BankAccountData;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * {@code inventory_bank_visit}: two villagers sharing one bank each sell their surplus bread, then,
 * refilled while panicking, wait out the panic and sell it again. Callers: {@link ScenarioRunner}
 * for {@code /ecapscenario} and for the automated standing check.
 */
final class InventoryBankVisitScene extends PenScene {

    static final String ID = "inventory_bank_visit";
    private static final BlockPos BANK = new BlockPos(10, 1, 6);
    private static final BlockPos CHEST = new BlockPos(10, 1, 7);
    private static final BlockPos FIRST_SPAWN = new BlockPos(5, 1, 12);
    private static final BlockPos SECOND_SPAWN = new BlockPos(15, 1, 12);
    private static final BlockPos HOSTILE = new BlockPos(10, 1, 14);
    /** Late enough that every villager's staggered daily visit is due. */
    private static final long VISIT_TIME = 8_000L;
    private static final int STOCKED_BREAD = 15;
    private static final int HELD_BREAD = 38;
    private static final int KEPT_BREAD = 30;

    private final List<Villager> visitors;
    private boolean refillOnPanic;

    InventoryBankVisitScene(ServerLevel level, BlockPos origin) {
        super(ID, level, origin);
        level.setBlock(at(BANK), ECAPBlocks.BANK.get().defaultBlockState()
                .setValue(BankBlock.FACING, Direction.EAST), Block.UPDATE_ALL);
        place(CHEST, ECAPBlocks.EMERALD_CHEST.get());
        VillageRegistryData.get(level).registerBankPosition(villageId, at(BANK));
        if (level.getBlockEntity(at(BANK)) instanceof BankBlockEntity bank) {
            bank.setVillageId(villageId);
        }
        if (level.getBlockEntity(at(CHEST)) instanceof EmeraldChestBlockEntity chest) {
            chest.setItem(0, new ItemStack(Items.BREAD, STOCKED_BREAD));
        }
        // Nitwits take no job, so nothing but the visit moves them with a purpose.
        visitors = List.of(spawnActor("first", VillagerProfession.NITWIT, FIRST_SPAWN),
                spawnActor("second", VillagerProfession.NITWIT, SECOND_SPAWN));
        visitors.forEach(villager -> villager.getInventory().setItem(0,
                new ItemStack(Items.BREAD, HELD_BREAD)));

        check("delivered", 1_200, 1, () -> visitors.stream().allMatch(this::sold));
        check("panic", 200, 1, () -> visitors.stream().allMatch(PenScene::panicking));
        check("resumed", 1_600, 1, () -> visitors.stream().allMatch(this::sold));
        startsOnRelease("delivered");
    }

    @Override
    public void release() {
        super.release();
        level.setDayTime(VISIT_TIME);
    }

    private boolean sold(Villager villager) {
        return villager.getInventory().countItem(Items.BREAD) == KEPT_BREAD
                && BankAccountData.get(level).getBalance(villager.getUUID()) > 0;
    }

    private static boolean visiting(Villager villager) {
        Set<VillagerTask> tasks = EnumSet.noneOf(VillagerTask.class);
        ActiveVillagerTasks.collect(villager, tasks);
        return tasks.contains(VillagerTask.VISITING_BANK);
    }

    @Override
    protected void watch() {
        for (Villager villager : visitors) {
            if (panicking(villager) && visiting(villager)) {
                violate("panic", "a villager visited the bank while panicking");
            }
        }
        if (refillOnPanic && visitors.stream().allMatch(PenScene::panicking)) {
            refillOnPanic = false;
            visitors.forEach(InventoryBankVisitScene::fillInventory);
        }
    }

    /** No empty slot, so the visit is due again although today's has been made. */
    private static void fillInventory(Villager villager) {
        villager.getInventory().setItem(0, new ItemStack(Items.BREAD, HELD_BREAD));
        for (int slot = 1; slot < villager.getInventory().getContainerSize(); slot++) {
            villager.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
        }
    }

    @Override
    public List<String> actions() {
        return List.of("panic", "calm");
    }

    @Override
    protected String perform(String actionId) {
        if (actionId.equals("panic")) {
            String message = showHostile(HOSTILE);
            refillOnPanic = true;
            begin("panic");
            return message + "; the inventories fill once both villagers panic";
        }
        removeHostile();
        begin("resumed");
        return "the pillager is gone; watching for both villagers to sell their bread";
    }

    @Override
    protected String describe(Villager villager) {
        return format("bread", villager.getInventory().countItem(Items.BREAD),
                "account", BankAccountData.get(level).getBalance(villager.getUUID()),
                "visiting", visiting(villager));
    }

    @Override
    protected void removeRecords(VillageRegistryData registry) {
        registry.deregisterBankPosition(villageId, at(BANK));
    }
}

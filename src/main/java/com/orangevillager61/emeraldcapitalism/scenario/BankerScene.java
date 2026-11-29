package com.orangevillager61.emeraldcapitalism.scenario;

import com.orangevillager61.emeraldcapitalism.block.BankBlock;
import com.orangevillager61.emeraldcapitalism.block.entity.BankBlockEntity;
import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;

/**
 * {@code banker_work}: an unemployed villager takes a village bank's job, holds the work side,
 * flees a hostile, returns, and goes to bed. Callers: {@link ScenarioRunner} for
 * {@code /ecapscenario} and for the automated standing check.
 */
final class BankerScene extends PenScene {

    static final String ID = "banker_work";
    private static final BlockPos BANK = new BlockPos(10, 1, 6);
    private static final BlockPos BED = new BlockPos(4, 1, 14);
    private static final BlockPos SPAWN = new BlockPos(4, 1, 6);
    private static final BlockPos HOSTILE = new BlockPos(10, 1, 13);
    /** Observations in a row at the work side, so walking past it does not count. */
    private static final int HOLD_SAMPLES = 3;

    private final Villager banker;

    BankerScene(ServerLevel level, BlockPos origin) {
        super(ID, level, origin);
        level.setBlock(at(BANK), ECAPBlocks.BANK.get().defaultBlockState()
                .setValue(BankBlock.FACING, Direction.EAST), Block.UPDATE_ALL);
        VillageRegistryData.get(level).registerBankPosition(villageId, at(BANK));
        if (level.getBlockEntity(at(BANK)) instanceof BankBlockEntity bank) {
            bank.setVillageId(villageId);
        }
        placeBed(BED);
        banker = spawnActor("banker", VillagerProfession.NONE, SPAWN);

        check("employed", 1_200, 1, () -> banker.getVillagerData().getProfession()
                == ECAPVillagerProfessions.BANKER.get());
        check("work", 2_400, HOLD_SAMPLES, () -> atWorkSide() && activity() == Activity.WORK);
        check("panic", 200, 1, () -> panicking(banker));
        check("calm", 900, HOLD_SAMPLES, () -> atWorkSide() && !panicking(banker));
        check("rest", 1_200, 1, banker::isSleeping);
        startsOnRelease("employed", "work");
    }

    private boolean atWorkSide() {
        BlockState state = level.getBlockState(at(BANK));
        return state.is(ECAPBlocks.BANK.get())
                && BankBlock.isAtBankerWorkPos(state, at(BANK), banker.position());
    }

    private Activity activity() {
        return banker.getBrain().getActiveNonCoreActivity().orElse(null);
    }

    @Override
    public List<String> actions() {
        return List.of("panic", "calm", "rest");
    }

    @Override
    protected String perform(String actionId) {
        return switch (actionId) {
            case "panic" -> {
                String message = showHostile(HOSTILE);
                begin("panic");
                yield message + "; watching for the banker to panic";
            }
            case "calm" -> {
                removeHostile();
                begin("calm");
                yield "the pillager is gone; watching for the banker to return to the work side";
            }
            default -> {
                level.setDayTime(REST_TIME);
                begin("rest");
                yield "time set to " + REST_TIME + " (REST); watching for the banker to sleep";
            }
        };
    }

    @Override
    protected String describe(Villager villager) {
        return format("atWorkSide", atWorkSide(), "running", villager.getBrain().getRunningBehaviors().stream()
                .map(behavior -> behavior.debugString()).toList());
    }

    @Override
    protected void removeRecords(VillageRegistryData registry) {
        registry.deregisterBankPosition(villageId, at(BANK));
    }
}

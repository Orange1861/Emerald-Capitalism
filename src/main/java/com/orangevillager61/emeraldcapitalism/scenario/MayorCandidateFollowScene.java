package com.orangevillager61.emeraldcapitalism.scenario;

import com.orangevillager61.emeraldcapitalism.Config;
import com.orangevillager61.emeraldcapitalism.block.entity.BankBlockEntity;
import com.orangevillager61.emeraldcapitalism.entity.ai.ActiveVillagerTasks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import org.jetbrains.annotations.Nullable;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * {@code mayor_candidate_follow}: the player who runs {@code candidate} becomes the pen village's
 * governor candidate and walks past a wall through a door; the mayor follows until
 * {@code eligibility_off}. Callers: {@link ScenarioRunner} for {@code /ecapscenario} and for the
 * automated standing check.
 */
final class MayorCandidateFollowScene extends PenScene {

    static final String ID = "mayor_candidate_follow";
    private static final BlockPos SPAWN = new BlockPos(4, 1, 9);
    private static final int WALL_X = 10;
    private static final BlockPos DOOR = new BlockPos(WALL_X, 1, 9);
    /** A bank the candidate does not control, so the village does not appoint a governor yet. */
    private static final BlockPos BANK = new BlockPos(2, 1, 2);
    private static final BlockPos MANAGER = new BlockPos(3, 1, 12);
    private static final double BESIDE_SQ = 16.0D;
    /** Observations in a row without following, so a gap between two sessions does not count. */
    private static final int STOPPED_SAMPLES = 3;

    private final Villager mayor;
    @Nullable
    private Player candidate;
    /** Whether the follow behavior has run for this candidate, so standing close is not enough. */
    private boolean followed;

    MayorCandidateFollowScene(ServerLevel level, BlockPos origin) {
        super(ID, level, origin);
        for (int dz = 1; dz < SIZE - 1; dz++) {
            if (dz != DOOR.getZ()) {
                place(new BlockPos(WALL_X, 1, dz), Blocks.STONE);
                place(new BlockPos(WALL_X, 2, dz), Blocks.STONE);
            }
        }
        BlockState door = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.EAST);
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        level.setBlock(at(DOOR), door, flags);
        level.setBlock(at(DOOR.above()), door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER), flags);
        level.setBlock(at(BANK), ECAPBlocks.BANK.get().defaultBlockState(), Block.UPDATE_ALL);
        VillageRegistryData.get(level).registerBankPosition(villageId, at(BANK));
        if (level.getBlockEntity(at(BANK)) instanceof BankBlockEntity bank) {
            bank.setVillageId(villageId);
        }
        mayor = spawnActor("mayor", ECAPVillagerProfessions.MAYOR.get(), SPAWN);
        employAsMayor(mayor, MANAGER);

        check("following", 1_200, 1, () -> followed && besideCandidate());
        check("through_door", 3_600, 1, () -> followed && besideCandidate() && pastWall(mayor.getX()));
        check("stopped", 400, STOPPED_SAMPLES, () -> !following());
    }

    private boolean following() {
        Set<VillagerTask> tasks = EnumSet.noneOf(VillagerTask.class);
        ActiveVillagerTasks.collect(mayor, tasks);
        return tasks.contains(VillagerTask.FOLLOWING_CANDIDATE);
    }

    @Override
    protected void watch() {
        followed |= following();
    }

    private boolean besideCandidate() {
        return candidate != null && mayor.distanceToSqr(candidate) <= BESIDE_SQ;
    }

    private boolean pastWall(double x) {
        return x > at(DOOR).getX() + 1;
    }

    @Override
    public List<String> actions() {
        return List.of("candidate", "eligibility_off");
    }

    @Override
    String performAsPlayer(String actionId, @Nullable Player player) {
        if (!actionId.equals("candidate")) {
            return perform(actionId);
        }
        if (player == null) {
            return "a player must run this action: the player becomes the candidate";
        }
        village.clearGovernorCandidate();
        // Village opinion keeps the candidacy open while the scene runs.
        village.adjustOpinionModifier(player.getUUID(), Config.governorCandidateOpinionThreshold + 1);
        if (!village.becomeGovernorCandidate(player.getUUID(),
                Config.governorCandidateOpinionThreshold + 1, level.getGameTime())) {
            return "this village did not accept a candidate (it may already have a governor)";
        }
        candidate = player;
        followed = false;
        begin("following");
        begin("through_door");
        return "you are the candidate; walk through the door and keep going at normal speed";
    }

    @Override
    protected String perform(String actionId) {
        village.clearGovernorCandidate();
        begin("stopped");
        return "candidacy ended; watching for the mayor to stop following";
    }

    @Override
    protected void removeRecords(VillageRegistryData registry) {
        registry.deregisterBankPosition(villageId, at(BANK));
    }

    @Override
    protected String describe(Villager villager) {
        return format("following", following(), "candidate", village.getGovernorCandidateId() != null);
    }
}

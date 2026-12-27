package com.orangevillager61.emeraldcapitalism.scenario;

import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerLadderClaims;
import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code route_capabilities_manual}: one walled lane per way through. Every villager is held until
 * its lane's action, then has to claim the job site at the far end with its own Brain and walk
 * there, so vanilla and the route capabilities do every step. {@code close_gate} shuts the gate in
 * a villager's face, and {@code invalidate_exit} blocks the exit straight ahead of one lane's
 * ladder, leaving a side ledge open. Callers: {@link ScenarioRunner} for {@code /ecapscenario} and for the automated
 * standing check.
 */
final class RouteCapabilityScene extends PenScene {

    static final String ID = "route_capabilities_manual";
    private static final int LIMIT = 2_400;
    /** Two above the highest thing a villager can stand on, so none steps onto a wall and leaves its lane. */
    private static final int WALL_HEIGHT = 9;
    /** Rows of glass between the lanes. */
    private static final List<Integer> WALL_ROWS = List.of(0, 2, 4, 7, 9, 11, 13, 16, SIZE - 1);
    private static final int START_X = 2;
    private static final int LADDER_X = 9;
    private static final int PLATFORM_X = LADDER_X + 1;
    private static final int JOB_X = 17;

    private static final BlockPos OAK_DOOR = new BlockPos(7, 1, 1);
    private static final BlockPos EMERALD_DOOR = new BlockPos(12, 1, 1);
    private static final BlockPos GATE = new BlockPos(LADDER_X, 1, 3);
    /** The exit straight ahead of the invalid-exit lane's ladder. */
    private static final BlockPos FRONT_EXIT = new BlockPos(PLATFORM_X, 6, 14);
    /** The highest rung that lane's villager may be on for the exit to be blocked. */
    private static final BlockPos BLOCKING_RUNG = new BlockPos(LADDER_X, 3, 14);

    private record Walker(Villager villager, BlockPos jobSite) {
    }

    private final Map<String, List<Walker>> lanes = new LinkedHashMap<>();
    private boolean exitBlockArmed;

    RouteCapabilityScene(ServerLevel level, BlockPos origin) {
        super(ID, level, origin);
        buildWalls();

        door(OAK_DOOR, Blocks.OAK_DOOR);
        door(EMERALD_DOOR, ECAPBlocks.EMERALD_DOOR.get());
        lane("door", walker("door", VillagerProfession.LIBRARIAN, Blocks.LECTERN,
                new BlockPos(START_X, 1, 1), new BlockPos(JOB_X, 1, 1)));

        set(GATE, Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.FACING, Direction.EAST));
        glass(GATE.getX(), GATE.getZ(), 3);
        lane("gate", walker("gate", VillagerProfession.CLERIC, Blocks.BREWING_STAND,
                new BlockPos(START_X, 1, 3), new BlockPos(JOB_X, 1, 3)));

        fill(8, 8, 5, 5, 2);
        fill(11, 11, 6, 6, 2);
        lane("obstacle", walker("obstacle", VillagerProfession.FLETCHER, Blocks.FLETCHING_TABLE,
                new BlockPos(START_X, 1, 5), new BlockPos(JOB_X, 1, 5)));

        fill(PLATFORM_X, SIZE - 2, 8, 8, 2);
        ladder(8, 2, Direction.WEST);
        lane("short_ladder", walker("short_ladder", VillagerProfession.CARTOGRAPHER, Blocks.CARTOGRAPHY_TABLE,
                new BlockPos(START_X, 1, 8), new BlockPos(JOB_X, 3, 8)));

        fill(PLATFORM_X, SIZE - 2, 10, 10, 5);
        ladder(10, 5, Direction.WEST);
        lane("tall_ladder", walker("tall_ladder", VillagerProfession.MASON, Blocks.STONECUTTER,
                new BlockPos(START_X, 1, 10), new BlockPos(JOB_X, 6, 10)));

        fill(1, LADDER_X - 1, 12, 12, 5);
        ladder(12, 5, Direction.EAST);
        // A lintel over the way out: without it the planner hops off partway, a safe three-block drop.
        for (int y = 3; y <= WALL_HEIGHT; y++) {
            place(new BlockPos(PLATFORM_X, y, 12), Blocks.STONE);
        }
        lane("descent", walker("descent", VillagerProfession.TOOLSMITH, Blocks.SMITHING_TABLE,
                new BlockPos(START_X, 6, 12), new BlockPos(JOB_X, 1, 12)));

        fill(PLATFORM_X, SIZE - 2, 14, 15, 5);
        // A ledge beside the ladder's top: the way off that stays open once the front is blocked.
        set(new BlockPos(LADDER_X, 5, 15), Blocks.STONE.defaultBlockState());
        ladder(14, 5, Direction.WEST);
        lane("invalid_exit", walker("invalid_exit", VillagerProfession.SHEPHERD, Blocks.LOOM,
                new BlockPos(START_X, 1, 14), new BlockPos(JOB_X, 6, 14)));

        fill(PLATFORM_X, SIZE - 2, 17, 18, 4);
        ladder(17, 4, Direction.WEST);
        lane("contention",
                walker("first", VillagerProfession.WEAPONSMITH, Blocks.GRINDSTONE,
                        new BlockPos(START_X, 1, 17), new BlockPos(JOB_X, 5, 17)),
                walker("second", VillagerProfession.BUTCHER, Blocks.SMOKER,
                        new BlockPos(START_X, 1, 18), new BlockPos(JOB_X, 5, 18)));

        check("ready", 200, 1, () -> true);
        lanes.forEach((name, walkers) -> check(name, LIMIT, 1, () -> walkers.stream().allMatch(this::arrived)));
        check("gate_opened", LIMIT, 1, () -> level.getBlockState(at(GATE)).getValue(FenceGateBlock.OPEN));
        check("exit_blocked", LIMIT, 1, () -> level.getBlockState(at(FRONT_EXIT)).is(Blocks.STONE));
        startsOnRelease("ready");
    }

    private void buildWalls() {
        for (int x = 0; x < SIZE; x++) {
            for (int z = 0; z < SIZE; z++) {
                if (x == 0 || x == SIZE - 1 || WALL_ROWS.contains(z)) {
                    glass(x, z, 1);
                }
            }
        }
    }

    private void glass(int x, int z, int fromY) {
        for (int y = fromY; y <= WALL_HEIGHT; y++) {
            place(new BlockPos(x, y, z), Blocks.GLASS);
        }
    }

    private void set(BlockPos local, BlockState state) {
        level.setBlock(at(local), state, Block.UPDATE_ALL);
    }

    private void fill(int fromX, int toX, int fromZ, int toZ, int height) {
        for (int x = fromX; x <= toX; x++) {
            for (int z = fromZ; z <= toZ; z++) {
                for (int y = 1; y <= height; y++) {
                    place(new BlockPos(x, y, z), Blocks.STONE);
                }
            }
        }
    }

    private void ladder(int z, int rungs, Direction facing) {
        for (int y = 1; y <= rungs; y++) {
            set(new BlockPos(LADDER_X, y, z), Blocks.LADDER.defaultBlockState()
                    .setValue(LadderBlock.FACING, facing));
        }
    }

    private void door(BlockPos local, Block door) {
        BlockState state = door.defaultBlockState().setValue(DoorBlock.FACING, Direction.EAST);
        // Neither half may be shape-updated while its partner is still missing.
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        level.setBlock(at(local), state.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER), flags);
        level.setBlock(at(local.above()), state.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER), flags);
        glass(local.getX(), local.getZ(), 3);
    }

    private Walker walker(String role, VillagerProfession profession, Block jobSite,
                          BlockPos start, BlockPos job) {
        place(job, jobSite);
        return new Walker(spawnActor(role, profession, start), at(job));
    }

    private void lane(String name, Walker... walkers) {
        lanes.put(name, List.of(walkers));
    }

    private boolean arrived(Walker walker) {
        Villager villager = walker.villager();
        BlockPos feet = villager.blockPosition();
        // Vanilla's path to a solid job site ends on top of it.
        int rise = feet.getY() - walker.jobSite().getY();
        return villager.isAlive()
                && villager.getBrain().getMemory(MemoryModuleType.JOB_SITE)
                .map(site -> site.pos().equals(walker.jobSite())).orElse(false)
                && (rise == 0 || rise == 1)
                && feet.distSqr(walker.jobSite()) <= 4.0D
                && !villager.onClimbable()
                && VillagerLadderClaims.claimedColumn(villager) == null;
    }

    @Override
    public void release() {
        super.release();
        // Each lane waits for its own action, so the scene pauses before every case.
        actors().forEach(actor -> actor.villager().setNoAi(true));
    }

    @Override
    public List<String> actions() {
        return List.of("door", "gate", "obstacle", "short_ladder", "tall_ladder", "descent",
                "invalid_exit", "contention", "close_gate", "invalidate_exit");
    }

    @Override
    protected String perform(String actionId) {
        if ("close_gate".equals(actionId)) {
            BlockState gate = level.getBlockState(at(GATE));
            if (!gate.getValue(FenceGateBlock.OPEN)) {
                return "the gate is already shut";
            }
            set(GATE, gate.setValue(FenceGateBlock.OPEN, false));
            return "the gate was shut";
        }
        if ("invalidate_exit".equals(actionId)) {
            if (exitClimber().blockPosition().getY() > at(BLOCKING_RUNG).getY()) {
                return "the villager is already too high; reset and run the lane again";
            }
            exitBlockArmed = true;
            return "the exit ahead of the ladder will be blocked while the villager is low on it";
        }
        List<Walker> walkers = lanes.get(actionId);
        if (walkers.stream().noneMatch(walker -> walker.villager().isNoAi())) {
            return "the " + actionId + " lane is already running";
        }
        level.setDayTime(WORK_TIME);
        walkers.forEach(walker -> walker.villager().setNoAi(false));
        begin(actionId);
        if ("gate".equals(actionId)) {
            begin("gate_opened");
        } else if ("invalid_exit".equals(actionId)) {
            begin("exit_blocked");
        }
        return "the " + actionId + " lane is released";
    }

    /**
     * Blocks the armed exit while its villager is low on the ladder. Higher up, the villager is
     * already stepping into the exit and the stone would land on it, which no player can do.
     */
    @Override
    public void everyTick() {
        if (!exitBlockArmed) {
            return;
        }
        BlockPos feet = exitClimber().blockPosition();
        BlockPos rung = at(BLOCKING_RUNG);
        if (feet.getX() == rung.getX() && feet.getZ() == rung.getZ()
                && feet.getY() >= rung.getY() - 1 && feet.getY() <= rung.getY()) {
            exitBlockArmed = false;
            // Two high, so it cannot be stepped onto from the top of the ladder.
            place(FRONT_EXIT, Blocks.STONE);
            place(FRONT_EXIT.above(), Blocks.STONE);
        }
    }

    private Villager exitClimber() {
        return lanes.get("invalid_exit").get(0).villager();
    }

    @Override
    protected void watch() {
        lanes.forEach((name, walkers) -> walkers.forEach(walker -> {
            Villager villager = walker.villager();
            if (!villager.isNoAi() && villager.isInWall()) {
                violate(name, "inside a block at " + villager.blockPosition().toShortString());
            }
        }));
    }

    @Override
    protected String describe(Villager villager) {
        BlockPos exit = VillagerLadderClaims.lastExit(villager);
        return format("ladderExit", exit == null ? "none" : exit.toShortString(),
                "ladderClaim", VillagerLadderClaims.claimedColumn(villager) == null ? "none" : "held");
    }

    @Override
    protected List<String> totals() {
        return actors().stream()
                .map(actor -> actor.role() + " pos=" + actor.villager().blockPosition().toShortString()
                        + describe(actor.villager()))
                .toList();
    }
}

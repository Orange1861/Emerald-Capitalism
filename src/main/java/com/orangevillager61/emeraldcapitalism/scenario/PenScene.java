package com.orangevillager61.emeraldcapitalism.scenario;

import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPPoiTypes;
import com.orangevillager61.emeraldcapitalism.util.EntityCreation;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import com.orangevillager61.emeraldcapitalism.world.village.VillagerPOIRecord;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * The shared frame of a scene built inside a 20x20 glass pen that is its own mod village: held
 * villagers, timed checkpoints judged from the world, and cleanup. Callers: the scenes
 * {@link BankerScene}, {@link LumberjackTreeScene}, {@link LumberjackFurnaceScene},
 * {@link FearScene}, {@link BeggingScene}, {@link WantedItemScene}, {@link RouteCapabilityScene},
 * {@link MayorCandidateFollowScene}, {@link MayorDoorRepairScene}, and {@link InventoryBankVisitScene}.
 */
abstract class PenScene implements Scenario {

    static final int SIZE = MixedVillageScene.SIZE;
    static final long WORK_TIME = MixedVillageScene.WORK_TIME;
    static final long REST_TIME = MixedVillageScene.REST_TIME;
    /** Clears room above the floor for the tallest tree. */
    private static final int HEIGHT = 12;
    private static final List<BlockPos> FLOOR_LIGHTS = List.of(
            new BlockPos(5, 0, 5), new BlockPos(5, 0, 14), new BlockPos(14, 0, 5),
            new BlockPos(14, 0, 14), new BlockPos(9, 0, 9));

    /** One villager in the scene. */
    record Actor(String role, Villager villager) {
    }

    private static final class Check {
        private final int timeoutTicks;
        private final int samplesNeeded;
        private final BooleanSupplier met;
        private long startedAt = -1L;
        private long passedAt = -1L;
        private int samples;
        @Nullable
        private String failure;

        private Check(int timeoutTicks, int samplesNeeded, BooleanSupplier met) {
            this.timeoutTicks = timeoutTicks;
            this.samplesNeeded = samplesNeeded;
            this.met = met;
        }
    }

    private final String id;
    protected final ServerLevel level;
    protected final BlockPos origin;
    protected final UUID villageId;
    protected final VillageRecord village;
    private final List<Actor> actors = new ArrayList<>();
    private final Map<String, Check> checks = new LinkedHashMap<>();
    private final List<String> startingChecks = new ArrayList<>();
    private final boolean mobGriefingBefore;
    private long releasedAt = -1L;
    @Nullable
    private Pillager hostile;

    protected PenScene(String id, ServerLevel level, BlockPos origin) {
        this.id = id;
        this.level = level;
        this.origin = origin;
        buildPen(level, origin);
        // Lumberjacks break blocks only while mob griefing is allowed.
        mobGriefingBefore = level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        level.setWeatherParameters(12_000, 0, false, false);
        this.village = VillageRegistryData.get(level)
                .getOrCreateVillage(UUID.randomUUID(), origin.offset(SIZE / 2, 1, SIZE / 2), penBounds());
        this.villageId = village.getVillageId();
    }

    private static void buildPen(ServerLevel level, BlockPos origin) {
        for (BlockPos pos : BlockPos.betweenClosed(origin, origin.offset(SIZE - 1, HEIGHT, SIZE - 1))) {
            int dx = pos.getX() - origin.getX();
            int dy = pos.getY() - origin.getY();
            int dz = pos.getZ() - origin.getZ();
            BlockState state;
            if (dy == 0) {
                state = floorState(dx, dz);
            } else if (dy <= 2 && (dx == 0 || dz == 0 || dx == SIZE - 1 || dz == SIZE - 1)) {
                state = Blocks.GLASS.defaultBlockState();
            } else {
                state = Blocks.AIR.defaultBlockState();
            }
            level.setBlock(pos, state, Block.UPDATE_ALL);
        }
    }

    private static BlockState floorState(int dx, int dz) {
        return FLOOR_LIGHTS.contains(new BlockPos(dx, 0, dz))
                ? Blocks.SEA_LANTERN.defaultBlockState() : Blocks.STONE.defaultBlockState();
    }

    private static void buildFloor(ServerLevel level, BlockPos origin) {
        for (int dx = 0; dx < SIZE; dx++) {
            for (int dz = 0; dz < SIZE; dz++) {
                level.setBlock(origin.offset(dx, 0, dz), floorState(dx, dz), Block.UPDATE_ALL);
            }
        }
    }

    private AABB penBounds() {
        return new AABB(origin.getX(), origin.getY() - 4, origin.getZ(),
                origin.getX() + SIZE, origin.getY() + HEIGHT + 1, origin.getZ() + SIZE);
    }

    protected final BlockPos at(BlockPos local) {
        return origin.offset(local);
    }

    protected final void place(BlockPos local, Block block) {
        level.setBlock(at(local), block.defaultBlockState(), Block.UPDATE_ALL);
    }

    protected final void placeBed(BlockPos footLocal) {
        BlockPos foot = at(footLocal);
        BlockState bed = Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.SOUTH);
        // Skip shape updates so neither half sees a missing partner while the other is placed.
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        level.setBlock(foot, bed.setValue(BedBlock.PART, BedPart.FOOT), flags);
        level.setBlock(foot.relative(Direction.SOUTH), bed.setValue(BedBlock.PART, BedPart.HEAD), flags);
    }

    /** Spawns a held village member. Its own Brain claims any job site and bed after release. */
    protected final Villager spawnActor(String role, VillagerProfession profession, BlockPos local) {
        Villager villager = EntityCreation.create(EntityType.VILLAGER, level);
        BlockPos spawn = at(local);
        villager.moveTo(spawn.getX() + 0.5D, spawn.getY(), spawn.getZ() + 0.5D, 0.0F, 0.0F);
        if (profession != VillagerProfession.NONE) {
            villager.setVillagerData(villager.getVillagerData().setProfession(profession));
            // Vanilla rebuilds the Brain on a profession change; the XP keeps it from resetting.
            villager.refreshBrain(level);
            villager.setVillagerXp(1);
        }
        villager.setNoAi(true);
        level.addFreshEntity(villager);
        village.addMember(new VillagerPOIRecord(
                villager.getUUID(), villager.getName().getString(), profession.name(),
                null, null, null, villager.getHealth(), VillagerPOIRecord.Status.ACTIVE,
                0, level.getGameTime()));
        actors.add(new Actor(role, villager));
        return villager;
    }

    /** Places a village manager and gives {@code mayor} its job site, as an appointment does. */
    protected final void employAsMayor(Villager mayor, BlockPos local) {
        place(local, ECAPBlocks.VILLAGE_MANAGER.get());
        BlockPos pos = at(local);
        level.getPoiManager().take(type -> type.is(ECAPPoiTypes.MAYOR.getKey()),
                (type, found) -> found.equals(pos), pos, 1);
        mayor.getBrain().setMemory(MemoryModuleType.JOB_SITE, GlobalPos.of(level.dimension(), pos));
    }

    protected final List<Actor> actors() {
        return actors;
    }

    /** Declares a checkpoint that passes once {@code met} holds for {@code samplesNeeded} observations. */
    protected final void check(String name, int timeoutTicks, int samplesNeeded, BooleanSupplier met) {
        checks.put(name, new Check(timeoutTicks, samplesNeeded, met));
    }

    /** Names the checkpoints that begin when the actors are released. */
    protected final void startsOnRelease(String... names) {
        startingChecks.addAll(List.of(names));
    }

    /** Starts or restarts a checkpoint. A recorded failure stays. */
    protected final void begin(String name) {
        Check check = checks.get(name);
        check.startedAt = level.getGameTime();
        check.passedAt = -1L;
        check.samples = 0;
    }

    protected final void cancel(String name) {
        Check check = checks.get(name);
        if (check.passedAt < 0L) {
            check.startedAt = -1L;
        }
    }

    /** Records a broken rule: the checkpoint stays failed until the scene is reset. */
    protected final void violate(String name, String reason) {
        Check check = checks.get(name);
        if (check.failure == null) {
            check.failure = reason;
        }
    }

    @Override
    public final String id() {
        return id;
    }

    @Override
    public final ServerLevel level() {
        return level;
    }

    @Override
    public void release() {
        level.setDayTime(WORK_TIME);
        for (Actor actor : actors) {
            actor.villager().setNoAi(false);
        }
        releasedAt = level.getGameTime();
        startingChecks.forEach(this::begin);
    }

    @Override
    public final boolean released() {
        return releasedAt >= 0L;
    }

    /** Spawns the held, harmless pillager villagers panic at; returns the message for the caller. */
    protected final String showHostile(BlockPos local) {
        if (level.getDifficulty() == Difficulty.PEACEFUL) {
            return "panic needs difficulty easy or higher; peaceful removes the hostile";
        }
        if (hostile == null || !hostile.isAlive()) {
            hostile = EntityCreation.create(EntityType.PILLAGER, level);
            BlockPos pos = at(local);
            hostile.moveTo(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D, 0.0F, 0.0F);
            hostile.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.CROSSBOW));
            hostile.setNoAi(true);
            hostile.setInvulnerable(true);
            hostile.setPersistenceRequired();
            level.addFreshEntity(hostile);
        }
        return "a held pillager has appeared";
    }

    protected final void removeHostile() {
        if (hostile != null) {
            hostile.discard();
            hostile = null;
        }
    }

    protected static boolean panicking(Villager villager) {
        return villager.getBrain().getActiveNonCoreActivity().orElse(null) == Activity.PANIC;
    }

    @Override
    public final String action(String actionId, @Nullable Player player) {
        return actions().contains(actionId) ? performAsPlayer(actionId, player) : null;
    }

    /** Overridden by a scene with an action that a player performs. */
    String performAsPlayer(String actionId, @Nullable Player player) {
        return perform(actionId);
    }

    /** Performs one of {@link #actions()}. */
    protected abstract String perform(String actionId);

    @Override
    public final void observe() {
        if (!released()) {
            return;
        }
        watch();
        long now = level.getGameTime();
        for (Check check : checks.values()) {
            if (check.startedAt < 0L || check.passedAt >= 0L || now - check.startedAt > check.timeoutTicks) {
                continue;
            }
            check.samples = check.met.getAsBoolean() ? check.samples + 1 : 0;
            if (check.samples >= check.samplesNeeded) {
                check.passedAt = now;
            }
        }
    }

    /** Called once per observation, before the checkpoints, to look for broken rules. */
    protected void watch() {
    }

    @Override
    public final Status status(String name) {
        Check check = checks.get(name);
        if (check == null) {
            return Status.NOT_RUN;
        }
        if (check.failure != null) {
            return Status.FAIL;
        }
        if (check.passedAt >= 0L) {
            return Status.PASS;
        }
        if (check.startedAt < 0L) {
            return Status.NOT_RUN;
        }
        return level.getGameTime() - check.startedAt > check.timeoutTicks ? Status.FAIL : Status.WAITING;
    }

    @Override
    public final List<String> result() {
        List<String> lines = new ArrayList<>();
        long now = level.getGameTime();
        lines.add(id + ": " + (released() ? "released " + (now - releasedAt) + " ticks ago" : "held, not started")
                + ", day time " + (level.getDayTime() % 24_000L));
        checks.forEach((name, check) -> {
            Status status = status(name);
            StringBuilder line = new StringBuilder(name).append(' ').append(status);
            if (check.failure != null) {
                line.append(": ").append(check.failure);
            } else if (check.passedAt >= 0L) {
                line.append(" after ").append(check.passedAt - check.startedAt).append(" ticks");
            } else if (status == Status.WAITING) {
                line.append(' ').append(now - check.startedAt).append('/').append(check.timeoutTicks)
                        .append(" ticks");
            }
            lines.add(line.toString());
        });
        lines.addAll(totals());
        return lines;
    }

    /** Extra read-only result lines, such as what is standing or held. */
    protected List<String> totals() {
        return List.of();
    }

    @Override
    public final List<String> inspect(@Nullable UUID target) {
        List<String> lines = new ArrayList<>();
        for (Actor actor : actors) {
            Villager villager = actor.villager();
            if (target != null && !target.equals(villager.getUUID())) {
                continue;
            }
            lines.add(actor.role()
                    + " alive=" + villager.isAlive()
                    + " heldNoAi=" + villager.isNoAi()
                    + " profession=" + villager.getVillagerData().getProfession().name()
                    + " activity=" + villager.getBrain().getActiveNonCoreActivity()
                    .map(Activity::getName).orElse("none")
                    + " sleeping=" + villager.isSleeping()
                    + " pos=" + villager.blockPosition().toShortString()
                    + " jobSite=" + villager.getBrain().getMemory(MemoryModuleType.JOB_SITE)
                    .map(pos -> pos.pos().toShortString()).orElse("none")
                    + " walkTarget=" + villager.getBrain().getMemory(MemoryModuleType.WALK_TARGET)
                    .map(WalkTarget::getTarget)
                    .map(walk -> walk.currentBlockPosition().toShortString()).orElse("none")
                    + describe(villager));
        }
        return lines;
    }

    /** Job-specific inspection text, starting with a space. */
    protected String describe(Villager villager) {
        return "";
    }

    protected final List<ItemEntity> droppedItems() {
        return level.getEntitiesOfClass(ItemEntity.class, penBounds());
    }

    protected static String format(Object... pairs) {
        StringBuilder text = new StringBuilder();
        for (int index = 0; index + 1 < pairs.length; index += 2) {
            text.append(String.format(Locale.ROOT, " %s=%s", pairs[index], pairs[index + 1]));
        }
        return text.toString();
    }

    /** Removes scene-owned world records before the village itself is removed. */
    protected void removeRecords(VillageRegistryData registry) {
    }

    @Override
    public final void reset() {
        removeHostile();
        for (Actor actor : actors) {
            actor.villager().discard();
        }
        VillageRegistryData registry = VillageRegistryData.get(level);
        removeRecords(registry);
        registry.removeScenarioVillage(villageId);
        for (BlockPos pos : BlockPos.betweenClosed(origin.above(), origin.offset(SIZE - 1, HEIGHT, SIZE - 1))) {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        }
        // After the blocks, so nothing a removed container spilled is left behind.
        droppedItems().forEach(ItemEntity::discard);
        // The floor too: a scene's farmland left here would be buried under the floor of one
        // loaded from this floor, and registered as that village's farmland.
        buildFloor(level, origin);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(mobGriefingBefore, level.getServer());
    }
}

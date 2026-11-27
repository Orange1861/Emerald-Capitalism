package com.orangevillager61.emeraldcapitalism.world.village;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.Encoder;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.orangevillager61.emeraldcapitalism.world.forestry.SaplingSpots;
import com.orangevillager61.emeraldcapitalism.Config;
import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.block.BankBlock;
import com.orangevillager61.emeraldcapitalism.block.VillageManagerBlock;
import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerNavigationTargets;
import com.orangevillager61.emeraldcapitalism.network.ProtocolStringLimits;
import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.navigation.ClaimLedger;
import com.orangevillager61.emeraldcapitalism.util.BankEmployeeLookup;
import com.orangevillager61.emeraldcapitalism.world.forestry.FurnacePool;
import com.orangevillager61.emeraldcapitalism.world.village.scan.AdaptiveChunkScanPlan;
import com.orangevillager61.emeraldcapitalism.world.village.scan.InitialVillageScanChunkLoadPool;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nullable;
import java.util.*;

/**
 * Represents a single village: its bell position, bounding box, and member villagers.
 * Bed and job-site caches are verified incrementally after the initial scan; block
 * events and bounding-box expansions add new positions. The initial scan also
 * tightens the bounds around discovered village blocks.
 */
public class VillageRecord {

    /** Number of blocks added on each side when shrinking the box to fit: one chunk. */
    private static final int BOUNDARY_MARGIN = 16;
    private static final int INITIAL_SCAN_PREFETCH_WINDOW = 4;
    private static final double MAX_PERSISTED_COORDINATE = 30_000_000.0D;
    private static final double MAX_PERSISTED_BOUNDING_EXTENT = 1_000_000.0D;
    private static final long FARMER_WORK_LEASE_TICKS = 200L;
    private static final long FARMER_WORK_RETRY_TICKS = 40L;
    private static final int FARMER_CELL_QUERY_PADDING = 32;
    private static final double FARMER_WORK_MAX_RANGE_SQ = 32.0D * 32.0D;

    /** Default welcome message shown when a player enters the village. */
    public static final String DEFAULT_WELCOME_MESSAGE = "Welcome to our village!";
    /** Number of ticks banks wait before reacting to a newly registered candidate. */
    public static final long GOVERNOR_CANDIDATE_ATTACK_GRACE_TICKS = 1_000L;
    static final int MAX_PERSISTED_MEMBERS = 4_096;
    static final int MAX_PERSISTED_OPINION_MODIFIERS = 4_096;
    static final int MAX_PERSISTED_GOVERNOR_CANDIDATES = 1;
    static final int MAX_PERSISTED_FARMLAND_POSITIONS = 65_536;
    static final int MAX_PERSISTED_WORK_CELLS = MAX_PERSISTED_FARMLAND_POSITIONS;
    public static final int MAX_PERSISTED_DOOR_POSITIONS = 65_536;
    private static final int MAX_PERSISTED_NAMING_PAIRS = 400;
    private static final int MAX_NAMING_ELEMENT_LENGTH = 64;
    private static final int MAX_NAMING_PAIR_LENGTH = MAX_NAMING_ELEMENT_LENGTH * 2 + 1;
    private static final int MAX_NAMING_BIOME_LENGTH = 64;
    private static final int MAX_DRIFT_RULE_LENGTH = 3;
    private static final int MAX_VILLAGER_NAMING_DRIFT_RULES = 2;

    private static final Codec<String> VILLAGE_NAME_CODEC = boundedStringCodec(
            ProtocolStringLimits.MAX_VILLAGE_NAME_LENGTH, "Village name").validate(name ->
            name.isBlank()
                    ? DataResult.error(() -> "Village name cannot be blank")
                    : DataResult.success(name));
    private static final Codec<String> NAMING_BIOME_CODEC = boundedStringCodec(
            MAX_NAMING_BIOME_LENGTH, "Villager naming biome");
    private static final Codec<String> WELCOME_MESSAGE_CODEC = boundedStringCodec(
            ProtocolStringLimits.MAX_WELCOME_MESSAGE_LENGTH, "Village welcome message");

    private record Bounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        private static final Codec<Bounds> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.DOUBLE.fieldOf("min_x").forGetter(Bounds::minX),
                Codec.DOUBLE.fieldOf("min_y").forGetter(Bounds::minY),
                Codec.DOUBLE.fieldOf("min_z").forGetter(Bounds::minZ),
                Codec.DOUBLE.fieldOf("max_x").forGetter(Bounds::maxX),
                Codec.DOUBLE.fieldOf("max_y").forGetter(Bounds::maxY),
                Codec.DOUBLE.fieldOf("max_z").forGetter(Bounds::maxZ)
        ).apply(instance, Bounds::new));
    }

    private static final Codec<AABB> AABB_CODEC = Bounds.CODEC.flatXmap(
            bounds -> {
                if (!Double.isFinite(bounds.minX()) || !Double.isFinite(bounds.minY())
                        || !Double.isFinite(bounds.minZ()) || !Double.isFinite(bounds.maxX())
                        || !Double.isFinite(bounds.maxY()) || !Double.isFinite(bounds.maxZ())) {
                    return DataResult.error(() -> "AABB coordinates must be finite");
                }
                if (Math.abs(bounds.minX()) > MAX_PERSISTED_COORDINATE
                        || Math.abs(bounds.minY()) > MAX_PERSISTED_COORDINATE
                        || Math.abs(bounds.minZ()) > MAX_PERSISTED_COORDINATE
                        || Math.abs(bounds.maxX()) > MAX_PERSISTED_COORDINATE
                        || Math.abs(bounds.maxY()) > MAX_PERSISTED_COORDINATE
                        || Math.abs(bounds.maxZ()) > MAX_PERSISTED_COORDINATE) {
                    return DataResult.error(() -> "AABB coordinates exceed the supported world range");
                }
                if (Math.abs(bounds.maxX() - bounds.minX()) > MAX_PERSISTED_BOUNDING_EXTENT
                        || Math.abs(bounds.maxY() - bounds.minY()) > MAX_PERSISTED_BOUNDING_EXTENT
                        || Math.abs(bounds.maxZ() - bounds.minZ()) > MAX_PERSISTED_BOUNDING_EXTENT) {
                    return DataResult.error(() -> "AABB extent exceeds the supported village range");
                }
                return DataResult.success(new AABB(
                        Math.min(bounds.minX(), bounds.maxX()),
                        Math.min(bounds.minY(), bounds.maxY()),
                        Math.min(bounds.minZ(), bounds.maxZ()),
                        Math.max(bounds.minX(), bounds.maxX()),
                        Math.max(bounds.minY(), bounds.maxY()),
                        Math.max(bounds.minZ(), bounds.maxZ())
                ));
            },
            box -> DataResult.success(new Bounds(
                    box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ
            ))
    );

    private static final Codec<List<String>> VILLAGER_NAMING_DRIFT_RULES_CODEC =
            boundedStringCodec(MAX_DRIFT_RULE_LENGTH, "Villager drift rule")
                    .sizeLimitedListOf(MAX_VILLAGER_NAMING_DRIFT_RULES).comapFlatMap(values -> {
                        if (values.size() > MAX_VILLAGER_NAMING_DRIFT_RULES) {
                            return DataResult.error(() -> "A village may persist at most two villager drift rules");
                        }
                        if (values.stream().anyMatch(rule -> !isValidDriftRule(rule))) {
                            return DataResult.error(() -> "A village may persist only D1 through D12");
                        }
                        if (new HashSet<>(values).size() != values.size()) {
                            return DataResult.error(() -> "A village may not persist duplicate villager drift rules");
                        }
                        return DataResult.success(normalizeDriftRules(values));
                    },
                    values -> values);
    private static final Codec<List<String>> VILLAGER_NAMING_ALLOCATED_PAIRS_CODEC =
            boundedStringCodec(MAX_NAMING_PAIR_LENGTH, "Villager naming pair")
                    .sizeLimitedListOf(MAX_PERSISTED_NAMING_PAIRS)
                    .comapFlatMap(values -> values.size() <= MAX_PERSISTED_NAMING_PAIRS
                    ? DataResult.success(values)
                    : DataResult.error(() -> "A village may persist at most "
                    + MAX_PERSISTED_NAMING_PAIRS + " villager naming pairs"),
                    values -> values);

    private record OpinionModifier(UUID playerId, int modifier) {
        private static final Codec<OpinionModifier> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                UUIDUtil.CODEC.fieldOf("player_id").forGetter(OpinionModifier::playerId),
                Codec.INT.fieldOf("modifier").forGetter(OpinionModifier::modifier)
        ).apply(instance, OpinionModifier::new));
    }

    private static final Codec<List<UUID>> GOVERNOR_CANDIDATES_CODEC =
            UUIDUtil.CODEC.sizeLimitedListOf(MAX_PERSISTED_GOVERNOR_CANDIDATES);

    /** Keeps the rest of a village usable when one persisted member is corrupt. */
    private static final Codec<List<VillagerPOIRecord>> MEMBERS_CODEC = Codec.of(
            new Encoder<>() {
                @Override
                public <T> DataResult<T> encode(List<VillagerPOIRecord> input, DynamicOps<T> ops, T prefix) {
                    return VillagerPOIRecord.CODEC.sizeLimitedListOf(MAX_PERSISTED_MEMBERS)
                            .encode(input, ops, prefix);
                }
            },
            new Decoder<>() {
                @Override
                public <T> DataResult<Pair<List<VillagerPOIRecord>, T>> decode(DynamicOps<T> ops, T input) {
                    return ops.getStream(input).flatMap(elements -> {
                        List<T> encodedMembers = elements.limit((long) MAX_PERSISTED_MEMBERS + 1).toList();
                        if (encodedMembers.size() > MAX_PERSISTED_MEMBERS) {
                            return DataResult.error(() -> "Village record exceeds "
                                    + MAX_PERSISTED_MEMBERS + " persisted members");
                        }
                        List<VillagerPOIRecord> members = new ArrayList<>();
                        for (T element : encodedMembers) {
                            VillagerPOIRecord.CODEC.parse(ops, element)
                                .resultOrPartial(message -> EmeraldCapitalism.LOGGER.warn(
                                        "[ECAP] Skipping corrupt villager POI record: {}", message))
                                .ifPresent(members::add);
                        }
                        return DataResult.success(Pair.of(members, ops.empty()));
                    });
                }
            }
    );

    private static final Codec<List<BlockPos>> DOOR_POSITIONS_CODEC =
            BlockPos.CODEC.sizeLimitedListOf(MAX_PERSISTED_DOOR_POSITIONS);

    private static final Codec<Direction> HORIZONTAL_DIRECTION_CODEC = Direction.CODEC.validate(direction ->
            direction.getAxis().isHorizontal()
                    ? DataResult.success(direction)
                    : DataResult.error(() -> "Door facing must be horizontal"));

    /** The block-state properties needed to restore a door to its original side and hinge. */
    public record DoorPlacement(Direction facing, DoorHingeSide hinge) {
        public DoorPlacement {
            Objects.requireNonNull(facing, "facing");
            Objects.requireNonNull(hinge, "hinge");
            if (!facing.getAxis().isHorizontal()) {
                throw new IllegalArgumentException("Door facing must be horizontal");
            }
        }

        private static DoorPlacement fromState(BlockState state) {
            if (!(state.getBlock() instanceof DoorBlock)) {
                throw new IllegalArgumentException("Door placement requires a door block state");
            }
            return new DoorPlacement(state.getValue(DoorBlock.FACING), state.getValue(DoorBlock.HINGE));
        }
    }

    private record PersistedDoorPlacement(BlockPos position, Direction facing, boolean rightHinge) {
        private static final Codec<PersistedDoorPlacement> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BlockPos.CODEC.fieldOf("position").forGetter(PersistedDoorPlacement::position),
                HORIZONTAL_DIRECTION_CODEC.fieldOf("facing").forGetter(PersistedDoorPlacement::facing),
                Codec.BOOL.fieldOf("right_hinge").forGetter(PersistedDoorPlacement::rightHinge)
        ).apply(instance, PersistedDoorPlacement::new));

        private static PersistedDoorPlacement from(Map.Entry<BlockPos, DoorPlacement> entry) {
            return new PersistedDoorPlacement(entry.getKey(), entry.getValue().facing(),
                    entry.getValue().hinge() == DoorHingeSide.RIGHT);
        }

        private DoorPlacement placement() {
            return new DoorPlacement(facing, rightHinge ? DoorHingeSide.RIGHT : DoorHingeSide.LEFT);
        }
    }

    private static final Codec<List<PersistedDoorPlacement>> DOOR_PLACEMENTS_CODEC =
            PersistedDoorPlacement.CODEC.sizeLimitedListOf(MAX_PERSISTED_DOOR_POSITIONS);

    /** Codec for the durable portion of a village record, excluding the extra door field. */
    private static final Codec<VillageRecord> BASE_CODEC = RecordCodecBuilder.create(instance -> instance.group(
            UUIDUtil.CODEC.fieldOf("village_id").forGetter(VillageRecord::getVillageId),
            BlockPos.CODEC.fieldOf("bell_position").forGetter(VillageRecord::getBellPosition),
            AABB_CODEC.fieldOf("bounding_box").forGetter(VillageRecord::getBoundingBox),
            AABB_CODEC.optionalFieldOf("initial_scan_anchor_bounds")
                    .forGetter(record -> Optional.ofNullable(record.initialScanAnchorBounds)),
            VILLAGE_NAME_CODEC.optionalFieldOf("name", "Village").forGetter(record -> record.name),
            NAMING_BIOME_CODEC.optionalFieldOf("villager_naming_biome", "plains")
                    .forGetter(record -> record.villagerNamingBiome),
            VILLAGER_NAMING_DRIFT_RULES_CODEC.optionalFieldOf("villager_naming_drift_rules", List.of())
                    .forGetter(record -> new ArrayList<>(record.villagerNamingDriftRules)),
            VILLAGER_NAMING_ALLOCATED_PAIRS_CODEC.optionalFieldOf("villager_naming_allocated_pairs", List.of())
                    .forGetter(record -> new ArrayList<>(record.villagerNamingAllocatedPairs)),
            MEMBERS_CODEC.optionalFieldOf("members", List.of())
                    .forGetter(record -> new ArrayList<>(record.members.values())),
            WELCOME_MESSAGE_CODEC.optionalFieldOf("welcome_message", DEFAULT_WELCOME_MESSAGE)
                    .forGetter(record -> record.welcomeMessage),
            Codec.BOOL.optionalFieldOf("abandoned_village", false)
                    .forGetter(VillageRecord::isAbandonedVillage),
            OpinionModifier.CODEC.sizeLimitedListOf(MAX_PERSISTED_OPINION_MODIFIERS)
                    .optionalFieldOf("opinion_modifiers", List.of())
                    .forGetter(VillageRecord::opinionModifiers),
            UUIDUtil.CODEC.optionalFieldOf("governor_id")
                    .forGetter(record -> Optional.ofNullable(record.governorId)),
            GOVERNOR_CANDIDATES_CODEC.optionalFieldOf("governor_candidates", List.of())
                    .forGetter(record -> record.governorCandidateId == null
                            ? List.of() : List.of(record.governorCandidateId)),
            BlockPos.CODEC.sizeLimitedListOf(MAX_PERSISTED_FARMLAND_POSITIONS)
                    .optionalFieldOf("farmland_registry", List.of())
                    .forGetter(record -> new ArrayList<>(record.farmlandRegistry)),
            BlockPos.CODEC.sizeLimitedListOf(MAX_PERSISTED_FARMLAND_POSITIONS)
                    .optionalFieldOf("mature_crop_work_queue", List.of())
                    .forGetter(record -> new ArrayList<>(record.matureCropWorkQueue))
            ).apply(instance, (villageId, bellPosition, boundingBox, initialScanAnchorBounds, name,
                       villagerNamingBiome, villagerNamingDriftRules, villagerNamingAllocatedPairs,
                       members, welcomeMessage, abandonedVillage, opinionModifiers, governorId,
                       governorCandidates, farmlandRegistry, matureCropWorkQueue) -> fromCodec(
            villageId, bellPosition, boundingBox, initialScanAnchorBounds, name, villagerNamingBiome,
            villagerNamingDriftRules, villagerNamingAllocatedPairs, members, welcomeMessage,
            abandonedVillage, opinionModifiers, governorId, governorCandidates, farmlandRegistry,
            List.of(), List.of(), matureCropWorkQueue)));

    /** Adds the door registry as a flat top-level field without exceeding the codec arity limit. */
    public static final Codec<VillageRecord> CODEC = Codec.of(
            new Encoder<>() {
                @Override
                public <T> DataResult<T> encode(VillageRecord input, DynamicOps<T> ops, T prefix) {
                    return BASE_CODEC.encode(input, ops, prefix)
                            .flatMap(encoded -> BlockPos.CODEC.sizeLimitedListOf(
                                            MAX_PERSISTED_FARMLAND_POSITIONS)
                                    .encodeStart(ops, new ArrayList<>(input.repairQueue))
                                    .flatMap(encodedRepairs -> ops.mergeToMap(encoded,
                                            ops.createString("repair_queue"), encodedRepairs)))
                            .flatMap(encoded -> {
                        List<T> positions = new ArrayList<>(input.doorRegistry.size());
                        for (BlockPos pos : input.doorRegistry) {
                            DataResult<T> encodedPos = BlockPos.CODEC.encodeStart(ops, pos);
                            if (encodedPos.error().isPresent()) {
                                return DataResult.error(() -> encodedPos.error().orElseThrow().message());
                            }
                            positions.add(encodedPos.result().orElseThrow());
                        }
                        return ops.mergeToMap(encoded, ops.createString("door_registry"),
                                ops.createList(positions.stream()))
                                .flatMap(withDoors -> {
                                    List<T> missingPositions = new ArrayList<>(input.missingDoorRegistry.size());
                                    for (BlockPos pos : input.missingDoorRegistry) {
                                        DataResult<T> encodedPos = BlockPos.CODEC.encodeStart(ops, pos);
                                        if (encodedPos.error().isPresent()) {
                                            return DataResult.error(() -> encodedPos.error().orElseThrow().message());
                                        }
                                        missingPositions.add(encodedPos.result().orElseThrow());
                                    }
                                    return ops.mergeToMap(withDoors, ops.createString("missing_door_registry"),
                                            ops.createList(missingPositions.stream()));
                                })
                                .flatMap(withMissingDoors -> DOOR_PLACEMENTS_CODEC.encodeStart(ops,
                                                input.doorPlacements.entrySet().stream()
                                                        .map(PersistedDoorPlacement::from)
                                                        .toList())
                                        .flatMap(encodedPlacements -> ops.mergeToMap(withMissingDoors,
                                                ops.createString("door_placements"), encodedPlacements)))
                                .flatMap(withDoorPlacements -> ops.mergeToMap(withDoorPlacements,
                                        ops.createString("farmland_repair_enabled"),
                                        ops.createBoolean(input.farmlandRepairEnabled)))
                                .flatMap(withFarmlandSetting -> ops.mergeToMap(withFarmlandSetting,
                                        ops.createString("door_repair_enabled"),
                                        ops.createBoolean(input.doorRepairEnabled)))
                                .flatMap(withDoorSetting -> ops.mergeToMap(withDoorSetting,
                                        ops.createString("governor_candidate_attack_grace_until"),
                                        ops.createLong(input.governorCandidateAttackGraceUntil)))
                                .flatMap(withGraceUntil -> mergeOptionalUuid(ops, withGraceUntil,
                                        "governor_candidate_attack_player",
                                        input.governorCandidateAttackPlayerId))
                                .flatMap(withGracePlayer -> mergeOptionalBlockPos(ops, withGracePlayer,
                                        "governor_candidate_attack_bank",
                                        input.governorCandidateAttackBankPos))
                                .flatMap(withGraceBank -> mergeOptionalUuid(ops, withGraceBank,
                                        "governor_candidate_attack_mayor",
                                        input.governorCandidateAttackMayorId))
                                .flatMap(withGraceMayor -> VillageType.CODEC.encodeStart(
                                                ops, input.villageType)
                                        .flatMap(encodedVillageType -> ops.mergeToMap(withGraceMayor,
                                                ops.createString("village_type"), encodedVillageType)))
                                .flatMap(withVillageType -> VillageColor.CODEC.encodeStart(
                                                ops, input.villageColor)
                                        .flatMap(encodedVillageColor -> ops.mergeToMap(withVillageType,
                                                ops.createString("village_color"), encodedVillageColor)))
                                .flatMap(withColor -> SaplingSpots.CODEC.encodeStart(ops, input.saplingSpots)
                                        .flatMap(encodedSpots -> ops.mergeToMap(withColor,
                                                ops.createString("sapling_spots"), encodedSpots)));
                    });
                }
            },
            new Decoder<>() {
                @Override
                public <T> DataResult<Pair<VillageRecord, T>> decode(DynamicOps<T> ops, T input) {
                    return BASE_CODEC.decode(ops, input).flatMap(decoded ->
                            ops.getMap(input).flatMap(map -> {
                                T encodedDoors = map.get(ops.createString("door_registry"));
                                T encodedSpots = map.get(ops.createString("sapling_spots"));
                                DataResult<SaplingSpots> saplingSpotsResult = encodedSpots == null
                                        ? DataResult.success(new SaplingSpots())
                                        : SaplingSpots.CODEC.parse(ops, encodedSpots);
                                T encodedRepairQueue = map.get(ops.createString("repair_queue"));
                                DataResult<List<BlockPos>> repairQueueResult = encodedRepairQueue == null
                                        ? DataResult.success(List.of())
                                        : BlockPos.CODEC.sizeLimitedListOf(MAX_PERSISTED_FARMLAND_POSITIONS)
                                                .parse(ops, encodedRepairQueue);
                                T encodedLegacyWorkCells = map.get(ops.createString("work_cells"));
                                DataResult<List<VillageWorkCell>> legacyWorkCellsResult =
                                        encodedLegacyWorkCells == null
                                                ? DataResult.success(List.of())
                                                : VillageWorkCell.CODEC.sizeLimitedListOf(MAX_PERSISTED_WORK_CELLS)
                                                        .parse(ops, encodedLegacyWorkCells);
                                T encodedVillageType = map.get(ops.createString("village_type"));
                                DataResult<VillageType> villageTypeResult = encodedVillageType == null
                                        ? DataResult.success(VillageType.PLAINS)
                                        : VillageType.CODEC.parse(ops, encodedVillageType);
                                T encodedVillageColor = map.get(ops.createString("village_color"));
                                DataResult<VillageColor> villageColorResult = encodedVillageColor == null
                                        ? DataResult.success(VillageColor.RED)
                                        : VillageColor.CODEC.parse(ops, encodedVillageColor);
                                DataResult<List<BlockPos>> doorsResult = encodedDoors == null
                                        ? DataResult.success(List.of())
                                        : DOOR_POSITIONS_CODEC.parse(ops, encodedDoors);
                                T encodedMissingDoors = map.get(ops.createString("missing_door_registry"));
                                DataResult<List<BlockPos>> missingDoorsResult = encodedMissingDoors == null
                                        ? DataResult.success(List.of())
                                        : DOOR_POSITIONS_CODEC.parse(ops, encodedMissingDoors);
                                T encodedDoorPlacements = map.get(ops.createString("door_placements"));
                                DataResult<List<PersistedDoorPlacement>> doorPlacementsResult =
                                        encodedDoorPlacements == null
                                                ? DataResult.success(List.of())
                                                : DOOR_PLACEMENTS_CODEC.parse(ops, encodedDoorPlacements);
                                return repairQueueResult.flatMap(repairQueue -> legacyWorkCellsResult.flatMap(legacyWorkCells ->
                                        doorsResult.flatMap(doors ->
                                        missingDoorsResult.flatMap(missingDoors ->
                                        doorPlacementsResult.flatMap(doorPlacements ->
                                                validateDoorPlacements(doorPlacements, doors, missingDoors)
                                                        .flatMap(validPlacements ->
                                                readOptionalBoolean(ops, map, "farmland_repair_enabled",
                                                decoded.getFirst().farmlandRepairEnabled).flatMap(farmlandEnabled ->
                                                readOptionalBoolean(ops, map, "door_repair_enabled",
                                                        decoded.getFirst().doorRepairEnabled).flatMap(doorEnabled ->
                                                        readOptionalLong(ops, map,
                                                                "governor_candidate_attack_grace_until",
                                                                decoded.getFirst().governorCandidateAttackGraceUntil)
                                                                .flatMap(graceUntil ->
                                                                        readOptionalUuid(ops, map,
                                                                                "governor_candidate_attack_player")
                                                                                .flatMap(gracePlayer ->
                                                                                        readOptionalBlockPos(ops, map,
                                                                                                "governor_candidate_attack_bank")
                                                                                                .flatMap(graceBank ->
                                                                                                        readOptionalUuid(ops, map,
                                                                                                                "governor_candidate_attack_mayor")
                                                                                                                .map(graceMayor -> {
                                                    decoded.getFirst().doorRegistry.addAll(doors);
                                                    decoded.getFirst().missingDoorRegistry.addAll(missingDoors);
                                                    decoded.getFirst().missingDoorRegistry.removeAll(
                                                            decoded.getFirst().doorRegistry);
                                                    decoded.getFirst().doorPlacements.putAll(validPlacements);
                                                    decoded.getFirst().farmlandRepairEnabled = farmlandEnabled;
                                                    decoded.getFirst().doorRepairEnabled = doorEnabled;
                                                    UUID candidateId = decoded.getFirst().governorCandidateId;
                                                    UUID gracePlayerId = gracePlayer.orElse(null);
                                                    BlockPos graceBankPos = graceBank.orElse(null);
                                                    UUID graceMayorId = graceMayor.orElse(null);
                                                    boolean completeGrace = candidateId != null
                                                            && candidateId.equals(gracePlayerId)
                                                            && graceBankPos != null
                                                            && graceMayorId != null;
                                                    decoded.getFirst().governorCandidateAttackPlayerId =
                                                            completeGrace ? gracePlayerId : null;
                                                    decoded.getFirst().governorCandidateAttackBankPos =
                                                            completeGrace ? graceBankPos : null;
                                                    decoded.getFirst().governorCandidateAttackMayorId =
                                                            completeGrace ? graceMayorId : null;
                                                    decoded.getFirst().governorCandidateAttackGraceUntil =
                                                            completeGrace ? graceUntil : 0L;
                                                    decoded.getFirst().mergeLegacyWorkCells(legacyWorkCells);
                                                    decoded.getFirst().mergeLegacyRepairQueue(repairQueue);
                                                    return decoded;
                                                })))))))))))).flatMap(decodedWithDoors ->
                                        villageTypeResult.flatMap(villageType ->
                                                villageColorResult.flatMap(villageColor ->
                                                saplingSpotsResult.map(saplingSpots -> {
                                                    decodedWithDoors.getFirst().villageType = villageType;
                                                    decodedWithDoors.getFirst().villageColor = villageColor;
                                                    decodedWithDoors.getFirst().saplingSpots.addAll(saplingSpots);
                                                    return decodedWithDoors;
                                                }))));
                            }));
                }
            }
    );

    private static DataResult<Map<BlockPos, DoorPlacement>> validateDoorPlacements(
            List<PersistedDoorPlacement> placements,
            List<BlockPos> doors,
            List<BlockPos> missingDoors
    ) {
        Set<BlockPos> trackedPositions = new HashSet<>(doors);
        trackedPositions.addAll(missingDoors);
        Map<BlockPos, DoorPlacement> validated = new HashMap<>();
        for (PersistedDoorPlacement persisted : placements) {
            BlockPos position = persisted.position().immutable();
            if (!trackedPositions.contains(position)) {
                return DataResult.error(() -> "Door placement has no tracked door at " + position);
            }
            if (validated.putIfAbsent(position, persisted.placement()) != null) {
                return DataResult.error(() -> "Duplicate persisted door placement at " + position);
            }
        }
        if (validated.size() != trackedPositions.size()) {
            return DataResult.error(() -> "Door placement data is missing for one or more tracked doors");
        }
        return DataResult.success(validated);
    }

    private static Codec<String> boundedStringCodec(int maxLength, String description) {
        return Codec.STRING.validate(value -> value.length() <= maxLength
                ? DataResult.success(value)
                : DataResult.error(() -> description + " exceeds " + maxLength + " characters"));
    }

    private static <T> DataResult<T> mergeOptionalUuid(DynamicOps<T> ops, T input, String key,
                                                       @Nullable UUID value) {
        if (value == null) {
            return DataResult.success(input);
        }
        return UUIDUtil.CODEC.encodeStart(ops, value)
                .flatMap(encoded -> ops.mergeToMap(input, ops.createString(key), encoded));
    }

    private static <T> DataResult<T> mergeOptionalBlockPos(DynamicOps<T> ops, T input, String key,
                                                           @Nullable BlockPos value) {
        if (value == null) {
            return DataResult.success(input);
        }
        return BlockPos.CODEC.encodeStart(ops, value)
                .flatMap(encoded -> ops.mergeToMap(input, ops.createString(key), encoded));
    }

    private final UUID villageId;
    private String name;
    /** Vanilla village palette captured when this village is first generated. */
    private VillageType villageType = VillageType.PLAINS;
    /** Random bed color selected from the village palette when it is first generated. */
    private VillageColor villageColor = VillageColor.RED;
    /** Stable substrate region used for personal pools and profession bynames. */
    private String villagerNamingBiome = "plains";
    /** Drift IDs are assigned once at founding and never recomputed on reload. */
    private final List<String> villagerNamingDriftRules = new ArrayList<>();
    /** Pair keys reserved in this village until its substrate pool is exhausted. */
    private final Set<String> villagerNamingAllocatedPairs = new HashSet<>();
    private BlockPos bellPosition;
    private AABB boundingBox;
    /** Known generated structure extent that an adaptive initial scan must cover before pruning directions. */
    private AABB initialScanAnchorBounds;
    private final Map<UUID, VillagerPOIRecord> members = new HashMap<>();
    /** Persistent per-player modifiers applied on top of the average villager reputation. */
    private final Map<UUID, Integer> opinionModifiers = new HashMap<>();
    /** The one player currently holding the governor role, if the village has appointed one. */
    @Nullable
    private UUID governorId;
    /** The one player currently standing as governor candidate, if any. */
    @Nullable
    private UUID governorCandidateId;
    /** Candidate UUID associated with the bank/mayor attack grace tuple. */
    @Nullable
    private UUID governorCandidateAttackPlayerId;
    /** Bank position associated with the bank/mayor attack grace tuple. */
    @Nullable
    private BlockPos governorCandidateAttackBankPos;
    /** Mayor UUID associated with the bank/mayor attack grace tuple. */
    @Nullable
    private UUID governorCandidateAttackMayorId;
    /** Absolute game-time tick at which bank hostility toward the candidate may begin. */
    private long governorCandidateAttackGraceUntil;

    /** True when this village was generated from vanilla's zombie/abandoned pools. */
    private boolean abandonedVillage;

    /** Welcome message shown when a player enters the village bounding box. Empty string = disabled. */
    private String welcomeMessage = DEFAULT_WELCOME_MESSAGE;

    // Cached block positions

    /** Cached bed HEAD positions inside the bounding box. */
    private final Set<BlockPos> cachedBedPositions = new HashSet<>();
    /** Cached job-site block positions inside the bounding box. */
    private final Map<BlockPos, String> cachedJobSitePositions = new HashMap<>();
    /** Whether a full scan has been performed at least once. */
    private boolean cacheInitialized = false;

    // Farmland tracking

    /** All farmland positions within the village bounding box. */
    private final Set<BlockPos> farmlandRegistry = new HashSet<>();
    /** Lower-half positions of all doors within the village bounding box. */
    private final Set<BlockPos> doorRegistry = new HashSet<>();
    /** Previously tracked door positions that are currently empty and need repair. */
    private final Set<BlockPos> missingDoorRegistry = new HashSet<>();
    /** Facing and hinge retained for active and missing doors so repairs reproduce their placement. */
    private final Map<BlockPos, DoorPlacement> doorPlacements = new HashMap<>();
    /** Farmland positions that need repair (trampled or turned to dirt). */
    private final Set<BlockPos> repairQueue = new HashSet<>();
    /** Mature crop positions waiting for harvest/replant work. */
    private final Set<BlockPos> matureCropWorkQueue = new HashSet<>();
    /** Transient materialized non-empty, chunk-aligned farmer work cells. */
    private final Map<VillageWorkCell.Key, VillageWorkCell> workCells = new HashMap<>();
    /** Transient loaded, eligible farmer roster for this village. */
    private final Set<UUID> farmerRoster = new HashSet<>();
    /** Transient claims on shared village work targets; rebuilt from durable progress after a reload. */
    private final ClaimLedger claimLedger = new ClaimLedger();
    /** Trees this village planted. Saved: a planted tree is real progress. */
    private final SaplingSpots saplingSpots = new SaplingSpots();
    /** Transient lumbermill furnace pool, created on first use so its reload grace starts then. */
    @Nullable
    private FurnacePool furnacePool;
    private long lastFurnaceReconcileTick = Long.MIN_VALUE;
    /** Farmland positions currently claimed by a farmer for repair. Cleared on server load. */
    private final Set<BlockPos> claimedPositions = new HashSet<>();
    /** Mature-crop positions currently claimed by a farmer for queued harvest. */
    private final Set<BlockPos> claimedMatureCropPositions = new HashSet<>();
    /** Missing-door positions currently claimed by a mayor for repair. Cleared on server load. */
    private final Set<BlockPos> claimedDoorPositions = new HashSet<>();
    private final Map<BlockPos, UUID> doorClaimOwners = new HashMap<>();
    /** Whether farmer repair work is enabled for this village. */
    private boolean farmlandRepairEnabled = Config.enableFarmlandRepair;
    /** Whether door cache repair/tracking is enabled for this village. */
    private boolean doorRepairEnabled = true;

    /** Transient cursor and replacement caches for a budgeted full scan. */
    private FullScanState fullScanState;
    /** True until the manager has refreshed villagers and published the completed scan. */
    private boolean fullScanCompletionPending;
    /** Round-robin cursor for bounded loaded-cache verification. */
    private int verificationCursor;
    /** Round-robin cursor for bounded mature-crop queue verification. */
    private int matureCropVerificationCursor;

    private static final class FullScanState {
        private final int minX, minY, minZ, maxX, maxY, maxZ;
        private final int minChunkX, maxChunkX, minChunkZ, maxChunkZ;
        private final AdaptiveChunkScanPlan adaptivePlan;
        private final Set<AdaptiveChunkScanPlan.ChunkCoordinate> knownInterestingChunks;
        private int chunkX, chunkZ;
        private int x, y, z;
        private boolean currentChunkInteresting;
        private final Map<Integer, Boolean> currentChunkSectionCandidates = new HashMap<>();
        /** True when this adaptive pass had to skip a chunk that was not available. */
        private boolean encounteredUnavailableChunk;
        private final Set<BlockPos> beds = new HashSet<>();
        private final Map<BlockPos, String> jobSites = new HashMap<>();
        private final Set<BlockPos> farmland = new HashSet<>();
        private final Set<BlockPos> matureCrops = new HashSet<>();
        private final Set<BlockPos> doors = new HashSet<>();
        private final Map<BlockPos, DoorPlacement> doorPlacements = new HashMap<>();

        private FullScanState(
                AABB area,
                BlockPos bell,
                AABB requiredBounds,
                Collection<BlockPos> knownFarmland,
                Collection<BlockPos> knownDoors,
                boolean adaptive
        ) {
            minX = (int) Math.floor(area.minX);
            minY = (int) Math.floor(area.minY);
            minZ = (int) Math.floor(area.minZ);
            maxX = (int) Math.floor(area.maxX);
            maxY = (int) Math.floor(area.maxY);
            maxZ = (int) Math.floor(area.maxZ);
            minChunkX = minX >> 4;
            maxChunkX = maxX >> 4;
            minChunkZ = minZ >> 4;
            maxChunkZ = maxZ >> 4;

            if (adaptive) {
                Set<AdaptiveChunkScanPlan.ChunkCoordinate> requiredChunks = new HashSet<>();
                addRequiredBounds(requiredChunks, requiredBounds);
                knownInterestingChunks = new HashSet<>();
                for (BlockPos farmlandPos : knownFarmland) {
                    AdaptiveChunkScanPlan.ChunkCoordinate chunk = new AdaptiveChunkScanPlan.ChunkCoordinate(
                            farmlandPos.getX() >> 4,
                            farmlandPos.getZ() >> 4
                    );
                    requiredChunks.add(chunk);
                    knownInterestingChunks.add(chunk);
                }
                for (BlockPos doorPos : knownDoors) {
                    AdaptiveChunkScanPlan.ChunkCoordinate chunk = new AdaptiveChunkScanPlan.ChunkCoordinate(
                            doorPos.getX() >> 4,
                            doorPos.getZ() >> 4
                    );
                    requiredChunks.add(chunk);
                    knownInterestingChunks.add(chunk);
                }
                adaptivePlan = new AdaptiveChunkScanPlan(
                        bell.getX() >> 4,
                        bell.getZ() >> 4,
                        minChunkX,
                        maxChunkX,
                        minChunkZ,
                        maxChunkZ,
                        requiredChunks
                );
                setCurrentChunk(adaptivePlan.currentChunk());
            } else {
                adaptivePlan = null;
                knownInterestingChunks = Set.of();
                chunkX = minChunkX;
                chunkZ = minChunkZ;
                resetBlockCursor();
            }
        }

        private static void addRequiredBounds(
                Set<AdaptiveChunkScanPlan.ChunkCoordinate> requiredChunks,
                AABB requiredBounds
        ) {
            if (requiredBounds == null) {
                return;
            }
            int requiredMinChunkX = (int) Math.floor(requiredBounds.minX) >> 4;
            int requiredMaxChunkX = (int) Math.floor(requiredBounds.maxX) >> 4;
            int requiredMinChunkZ = (int) Math.floor(requiredBounds.minZ) >> 4;
            int requiredMaxChunkZ = (int) Math.floor(requiredBounds.maxZ) >> 4;
            for (int requiredChunkX = requiredMinChunkX; requiredChunkX <= requiredMaxChunkX; requiredChunkX++) {
                for (int requiredChunkZ = requiredMinChunkZ; requiredChunkZ <= requiredMaxChunkZ; requiredChunkZ++) {
                    requiredChunks.add(new AdaptiveChunkScanPlan.ChunkCoordinate(requiredChunkX, requiredChunkZ));
                }
            }
        }

        private void setCurrentChunk(AdaptiveChunkScanPlan.ChunkCoordinate chunk) {
            chunkX = chunk.x();
            chunkZ = chunk.z();
            currentChunkInteresting = knownInterestingChunks.contains(chunk);
            currentChunkSectionCandidates.clear();
            resetBlockCursor();
        }

        private void resetBlockCursor() {
            x = currentMinX();
            y = minY;
            z = currentMinZ();
        }

        private boolean advance() {
            if (++y > maxY) {
                y = minY;
                if (++x > currentMaxX()) {
                    x = currentMinX();
                    if (++z > currentMaxZ()) {
                        return advanceChunk();
                    }
                }
            }
            return false;
        }

        /** Advances past the remainder of the current unloaded chunk column. */
        private boolean skipUnloadedChunkColumn() {
            return advanceChunk(currentChunkInteresting
                    ? AdaptiveChunkScanPlan.ChunkOutcome.INTERESTING
                    : AdaptiveChunkScanPlan.ChunkOutcome.UNKNOWN);
        }

        /** Skips the current 16-block-high section slice for one horizontal block column. */
        private boolean skipCurrentSectionColumn() {
            y = Math.min(maxY, ((y >> 4) << 4) + 15);
            return advance();
        }

        private boolean currentSectionMayContainCandidates(LevelChunk chunk) {
            int sectionIndex = chunk.getSectionIndex(y);
            LevelChunkSection[] sections = chunk.getSections();
            if (sectionIndex < 0 || sectionIndex >= sections.length) {
                return false;
            }
            return currentChunkSectionCandidates.computeIfAbsent(
                    sectionIndex,
                    ignored -> sections[sectionIndex].maybeHas(VillageRecord::isFullScanCandidate)
            );
        }

        /** Section palettes may change between server ticks, so false results live for one slice. */
        private void beginSlice() {
            currentChunkSectionCandidates.clear();
        }

        private List<AdaptiveChunkScanPlan.ChunkCoordinate> upcomingChunks(int limit) {
            return adaptivePlan == null ? List.of() : adaptivePlan.upcomingChunks(limit);
        }

        private boolean advanceChunk() {
            return advanceChunk(currentChunkInteresting
                    ? AdaptiveChunkScanPlan.ChunkOutcome.INTERESTING
                    : AdaptiveChunkScanPlan.ChunkOutcome.EMPTY);
        }

        private boolean advanceChunk(AdaptiveChunkScanPlan.ChunkOutcome outcome) {
            if (adaptivePlan != null) {
                adaptivePlan.completeCurrentChunk(outcome);
                if (adaptivePlan.isComplete()) {
                    return true;
                }
                setCurrentChunk(adaptivePlan.currentChunk());
                return false;
            }

            if (++chunkX > maxChunkX) {
                chunkX = minChunkX;
                chunkZ++;
            }
            if (chunkZ > maxChunkZ) {
                return true;
            }
            currentChunkSectionCandidates.clear();
            resetBlockCursor();
            return false;
        }

        private void markCurrentChunkInteresting() {
            currentChunkInteresting = true;
        }

        private int currentMinX() {
            return Math.max(minX, chunkX << 4);
        }

        private int currentMaxX() {
            return Math.min(maxX, (chunkX << 4) + 15);
        }

        private int currentMinZ() {
            return Math.max(minZ, chunkZ << 4);
        }

        private int currentMaxZ() {
            return Math.min(maxZ, (chunkZ << 4) + 15);
        }
    }

    public VillageRecord(UUID villageId, BlockPos bellPosition, AABB boundingBox) {
        this(villageId, bellPosition, boundingBox, VillageType.PLAINS);
    }

    public VillageRecord(UUID villageId, BlockPos bellPosition, AABB boundingBox,
                         VillageType villageType) {
        this(villageId, bellPosition, boundingBox, villageType, VillageColor.RED);
    }

    public VillageRecord(UUID villageId, BlockPos bellPosition, AABB boundingBox,
                         VillageType villageType, VillageColor villageColor) {
        this.villageId = villageId;
        this.name = "Village";
        this.bellPosition = bellPosition.immutable();
        this.boundingBox = boundingBox;
        this.villageType = Objects.requireNonNull(villageType, "villageType");
        this.villageColor = Objects.requireNonNull(villageColor, "villageColor");
    }

    private static VillageRecord fromCodec(
            UUID villageId,
            BlockPos bellPosition,
            AABB boundingBox,
            Optional<AABB> initialScanAnchorBounds,
            String name,
            String villagerNamingBiome,
            List<String> villagerNamingDriftRules,
            List<String> villagerNamingAllocatedPairs,
            List<VillagerPOIRecord> members,
            String welcomeMessage,
            boolean abandonedVillage,
            List<OpinionModifier> opinionModifiers,
            Optional<UUID> governorId,
            List<UUID> governorCandidates,
            List<BlockPos> farmlandRegistry,
            List<BlockPos> doorRegistry,
            List<BlockPos> missingDoorRegistry,
            List<BlockPos> matureCropWorkQueue
    ) {
        VillageRecord record = new VillageRecord(villageId, bellPosition, boundingBox);
        record.initialScanAnchorBounds = initialScanAnchorBounds.orElse(null);
        record.name = name;
        record.villagerNamingBiome = com.orangevillager61.emeraldcapitalism.world.village.naming.villager.VillagerNamingData
                .normalizeBiome(villagerNamingBiome);
        record.villagerNamingDriftRules.addAll(normalizeDriftRules(villagerNamingDriftRules));
        record.villagerNamingAllocatedPairs.addAll(villagerNamingAllocatedPairs);
        record.welcomeMessage = welcomeMessage;
        record.abandonedVillage = abandonedVillage;
        record.governorId = governorId.orElse(null);
        for (UUID candidateId : governorCandidates) {
            if (!candidateId.equals(record.governorId)) {
                record.governorCandidateId = candidateId;
                break;
            }
        }
        for (VillagerPOIRecord member : members) {
            if (record.members.putIfAbsent(member.getVillagerUUID(), member) != null) {
                EmeraldCapitalism.LOGGER.warn(
                        "[ECAP] Ignoring duplicate villager POI record for {}", member.getVillagerUUID());
            }
        }
        for (OpinionModifier opinionModifier : opinionModifiers) {
            if (opinionModifier.modifier() != 0) {
                if (record.opinionModifiers.putIfAbsent(
                        opinionModifier.playerId(), opinionModifier.modifier()) != null) {
                    EmeraldCapitalism.LOGGER.warn(
                            "[ECAP] Ignoring duplicate village opinion modifier for {}", opinionModifier.playerId());
                }
            }
        }
        record.farmlandRegistry.addAll(farmlandRegistry);
        record.doorRegistry.addAll(doorRegistry);
        record.missingDoorRegistry.addAll(missingDoorRegistry);
        for (BlockPos position : matureCropWorkQueue) {
            if (containsPos(boundingBox, position)) {
                record.matureCropWorkQueue.add(position.immutable());
            }
        }
        record.rebuildWorkCellIndex();
        return record;
    }

    /** Migrates the phase-2 persisted cell buckets into canonical position sets. */
    private void mergeLegacyWorkCells(Collection<VillageWorkCell> persistedCells) {
        for (VillageWorkCell persistedCell : persistedCells) {
            for (BlockPos position : persistedCell.getFarmlandRepairPositions()) {
                if (containsPos(boundingBox, position)) {
                    repairQueue.add(position.immutable());
                }
            }
            for (BlockPos position : persistedCell.getMatureCropWorkPositions()) {
                if (containsPos(boundingBox, position)) {
                    matureCropWorkQueue.add(position.immutable());
                }
            }
        }
        rebuildWorkCellIndex();
    }

    /** Merges the legacy top-level repair queue with the cell index on load. */
    private void mergeLegacyRepairQueue(Collection<BlockPos> persistedPositions) {
        for (BlockPos position : persistedPositions) {
            if (containsPos(boundingBox, position)) {
                addRepairQueuePosition(position);
            }
        }
        synchronizeRepairCells();
    }

    private void addRepairQueuePosition(BlockPos position) {
        BlockPos immutablePosition = position.immutable();
        repairQueue.add(immutablePosition);
        VillageWorkCell cell = workCells.computeIfAbsent(
                VillageWorkCell.Key.from(immutablePosition), VillageWorkCell::new);
        cell.addFarmlandRepair(immutablePosition);
    }

    /** Rebuilds only the transient spatial index from canonical queue sets. */
    private void rebuildWorkCellIndex() {
        workCells.clear();
        for (BlockPos position : repairQueue) {
            if (containsPos(boundingBox, position)) {
                workCells.computeIfAbsent(
                        VillageWorkCell.Key.from(position), VillageWorkCell::new)
                        .addFarmlandRepair(position);
            }
        }
        for (BlockPos position : matureCropWorkQueue) {
            if (containsPos(boundingBox, position)) {
                workCells.computeIfAbsent(
                        VillageWorkCell.Key.from(position), VillageWorkCell::new)
                        .addMatureCropWork(position);
            }
        }
    }

    private void synchronizeRepairCells() {
        workCells.values().forEach(cell ->
                cell.retainFarmlandRepairs(position -> repairQueue.contains(position)
                        && containsPos(boundingBox, position)));
        for (BlockPos position : repairQueue) {
            if (containsPos(boundingBox, position)) {
                addRepairQueuePosition(position);
            }
        }
        workCells.values().removeIf(VillageWorkCell::isEmpty);
    }

    private void pruneWorkCellsToBounds() {
        repairQueue.removeIf(position -> !containsPos(boundingBox, position));
        matureCropWorkQueue.removeIf(position -> !containsPos(boundingBox, position));
        workCells.values().forEach(cell -> {
            cell.retainFarmlandRepairs(position -> containsPos(boundingBox, position));
            cell.retainMatureCropWork(position -> containsPos(boundingBox, position));
        });
        synchronizeRepairCells();
        claimedPositions.retainAll(repairQueue);
        claimedMatureCropPositions.retainAll(matureCropWorkQueue);
        workCells.values().removeIf(VillageWorkCell::isEmpty);
    }

    private List<OpinionModifier> opinionModifiers() {
        List<OpinionModifier> entries = new ArrayList<>(opinionModifiers.size());
        for (Map.Entry<UUID, Integer> entry : opinionModifiers.entrySet()) {
            entries.add(new OpinionModifier(entry.getKey(), entry.getValue()));
        }
        return entries;
    }

    // Getters

    public UUID getVillageId() {
        return villageId;
    }

    public String getName() {
        return name;
    }

    public VillageType getVillageType() {
        return villageType;
    }

    public VillageColor getVillageColor() {
        return villageColor;
    }

    public void setName(String name) {
        Objects.requireNonNull(name, "Village name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("Village name cannot be blank");
        }
        this.name = ProtocolStringLimits.clamp(name, ProtocolStringLimits.MAX_VILLAGE_NAME_LENGTH);
    }

    public String getVillagerNamingBiome() {
        return villagerNamingBiome;
    }

    /** Returns the persisted founding drift IDs, never a recomputed snapshot. */
    public List<String> getVillagerNamingDriftRules() {
        return Collections.unmodifiableList(villagerNamingDriftRules);
    }

    public boolean hasVillagerNamingDriftRules() {
        return !villagerNamingDriftRules.isEmpty();
    }

    public boolean setVillagerNamingState(String biome, Collection<String> driftRules) {
        String normalizedBiome = com.orangevillager61.emeraldcapitalism.world.village.naming.villager.VillagerNamingData
                .normalizeBiome(biome);
        List<String> normalizedDriftRules = normalizeDriftRules(driftRules);
        boolean changed = !Objects.equals(villagerNamingBiome, normalizedBiome)
                || !villagerNamingDriftRules.equals(normalizedDriftRules);
        villagerNamingBiome = normalizedBiome;
        villagerNamingDriftRules.clear();
        villagerNamingDriftRules.addAll(normalizedDriftRules);
        return changed;
    }

    private static List<String> normalizeDriftRules(Collection<String> values) {
        Objects.requireNonNull(values, "driftRules");
        if (values.size() > MAX_VILLAGER_NAMING_DRIFT_RULES) {
            throw new IllegalArgumentException("A village may have at most two villager drift rules");
        }

        Set<String> unique = new HashSet<>();
        List<String> validated = new ArrayList<>(values.size());
        for (String rule : values) {
            Objects.requireNonNull(rule, "driftRules contains null");
            if (!isValidDriftRule(rule)) {
                throw new IllegalArgumentException("Village drift rule must be D1 through D12: " + rule);
            }
            if (!unique.add(rule)) {
                throw new IllegalArgumentException("A village may not contain duplicate drift rules: " + rule);
            }
            validated.add(rule);
        }

        return validated.stream()
                .sorted(Comparator.comparingInt(VillageRecord::driftRuleIndex))
                .toList();
    }

    private static int driftRuleIndex(String rule) {
        return Integer.parseInt(rule.substring(1));
    }

    private static boolean isValidDriftRule(String rule) {
        return rule != null && rule.matches("D(?:[1-9]|1[0-2])");
    }

    /** Reserves a personal element pair while the village pool still has room. */
    public boolean reserveVillagerNamingPair(String first, String second) {
        return villagerNamingAllocatedPairs.add(first + ":" + second);
    }

    public boolean hasVillagerNamingPair(String first, String second) {
        return villagerNamingAllocatedPairs.contains(first + ":" + second);
    }

    public int getVillagerNamingAllocatedPairCount() {
        return villagerNamingAllocatedPairs.size();
    }

    public String getWelcomeMessage() {
        return welcomeMessage;
    }

    public void setWelcomeMessage(String welcomeMessage) {
        this.welcomeMessage = ProtocolStringLimits.clamp(
                welcomeMessage, ProtocolStringLimits.MAX_WELCOME_MESSAGE_LENGTH);
    }

    public boolean isFarmlandRepairEnabled() {
        return farmlandRepairEnabled;
    }

    public boolean setFarmlandRepairEnabled(boolean enabled) {
        if (farmlandRepairEnabled == enabled) {
            return false;
        }
        farmlandRepairEnabled = enabled;
        if (!enabled) {
            claimedPositions.clear();
        }
        return true;
    }

    public boolean isDoorRepairEnabled() {
        return doorRepairEnabled;
    }

    public boolean setDoorRepairEnabled(boolean enabled) {
        if (doorRepairEnabled == enabled) {
            return false;
        }
        doorRepairEnabled = enabled;
        if (!enabled) {
            doorRegistry.clear();
            missingDoorRegistry.clear();
            doorPlacements.clear();
            claimedDoorPositions.clear();
            if (fullScanState != null) {
                fullScanState.doors.clear();
                fullScanState.doorPlacements.clear();
            }
        }
        return true;
    }

    public boolean isAbandonedVillage() {
        return abandonedVillage;
    }

    public void setAbandonedVillage(boolean abandonedVillage) {
        this.abandonedVillage = abandonedVillage;
    }

    public BlockPos getBellPosition() {
        return bellPosition;
    }

    public void setBellPosition(BlockPos bellPosition) {
        this.bellPosition = bellPosition.immutable();
    }

    public AABB getBoundingBox() {
        return boundingBox;
    }

    /**
     * Records the generated structure extent that initial adaptive scans must cross
     * before empty-ring pruning is allowed in each direction.
     *
     * @return true when the stored anchor bounds changed
     */
    public boolean setInitialScanAnchorBounds(AABB bounds) {
        Objects.requireNonNull(bounds, "bounds");
        AABB normalized = new AABB(
                Math.min(bounds.minX, bounds.maxX),
                Math.min(bounds.minY, bounds.maxY),
                Math.min(bounds.minZ, bounds.maxZ),
                Math.max(bounds.minX, bounds.maxX),
                Math.max(bounds.minY, bounds.maxY),
                Math.max(bounds.minZ, bounds.maxZ)
        );
        if (sameBounds(initialScanAnchorBounds, normalized)) {
            return false;
        }
        initialScanAnchorBounds = normalized;
        return true;
    }

    private static boolean sameBounds(AABB first, AABB second) {
        return first != null
                && Double.compare(first.minX, second.minX) == 0
                && Double.compare(first.minY, second.minY) == 0
                && Double.compare(first.minZ, second.minZ) == 0
                && Double.compare(first.maxX, second.maxX) == 0
                && Double.compare(first.maxY, second.maxY) == 0
                && Double.compare(first.maxZ, second.maxZ) == 0;
    }

    /**
     * Updates the bounding box. If the cache is initialized and the new box is
     * larger, only the delta volume (new minus old) is scanned for beds and
     * job sites. Positions that fall outside the new box are pruned.
     */
    public void setBoundingBox(AABB newBox, ServerLevel level) {
        AABB oldBox = this.boundingBox;
        this.boundingBox = newBox;
        VillageHostility.clearLookupCache();
        VillageOpinionCache.invalidateVillage(villageId);
        pruneWorkCellsToBounds();

        if (!cacheInitialized) {
            return;
        }

        // Prune positions no longer inside the new box
        cachedBedPositions.removeIf(pos -> !containsPos(newBox, pos));
        cachedJobSitePositions.keySet().removeIf(pos -> !containsPos(newBox, pos));
        farmlandRegistry.removeIf(pos -> !containsPos(newBox, pos));
        doorRegistry.removeIf(pos -> !containsPos(newBox, pos));
        missingDoorRegistry.removeIf(pos -> !containsPos(newBox, pos));
        doorPlacements.keySet().removeIf(pos -> !containsPos(newBox, pos));
        claimedPositions.removeIf(pos -> !containsPos(newBox, pos));
        claimedDoorPositions.removeIf(pos -> !containsPos(newBox, pos));

        // Scan only the delta volume (regions in newBox but not in oldBox)
        scanDeltaArea(level, oldBox, newBox);
    }

    /** Legacy setter without level: does not trigger delta scan. */
    public void setBoundingBox(AABB boundingBox) {
        this.boundingBox = boundingBox;
        pruneWorkCellsToBounds();
        VillageHostility.clearLookupCache();
        VillageOpinionCache.invalidateVillage(villageId);
    }

    /** Returns a live read-only view; mutate membership through {@link #addMember} or {@link #removeMember}. */
    public Map<UUID, VillagerPOIRecord> getMembers() {
        return Collections.unmodifiableMap(members);
    }

    public Map<UUID, VillagerPOIRecord> getMembersSnapshot() {
        return Collections.unmodifiableMap(new HashMap<>(members));
    }

    public boolean isCacheInitialized() {
        return cacheInitialized;
    }

    // Member management

    public void addMember(VillagerPOIRecord record) {
        members.put(record.getVillagerUUID(), record);
    }

    public void removeMember(UUID villagerUUID) {
        members.remove(villagerUUID);
    }

    public boolean hasMember(UUID villagerUUID) {
        return members.containsKey(villagerUUID);
    }

    /** Returns the persistent village-level opinion modifier for a player. */
    public int getOpinionModifier(UUID playerId) {
        return opinionModifiers.getOrDefault(playerId, 0);
    }

    /**
     * Applies a village-level opinion change to a player. The modifier is kept
     * separately from vanilla villager gossip so the ledger can explain the
     * average villager opinion plus concrete village actions.
     */
    public int adjustOpinionModifier(UUID playerId, int delta) {
        long requested = (long) opinionModifiers.getOrDefault(playerId, 0) + delta;
        int updated = (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, requested));
        if (updated == 0) {
            opinionModifiers.remove(playerId);
        } else {
            opinionModifiers.put(playerId, updated);
        }
        VillageOpinionCache.invalidateVillage(villageId);
        return updated;
    }

    private static <T> DataResult<Boolean> readOptionalBoolean(DynamicOps<T> ops, MapLike<T> map,
                                                               String key, boolean fallback) {
        T encoded = map.get(ops.createString(key));
        if (encoded == null) {
            return DataResult.success(fallback);
        }
        return Codec.BOOL.parse(ops, encoded);
    }

    private static <T> DataResult<Long> readOptionalLong(DynamicOps<T> ops, MapLike<T> map,
                                                         String key, long fallback) {
        T encoded = map.get(ops.createString(key));
        if (encoded == null) {
            return DataResult.success(fallback);
        }
        return Codec.LONG.validate(value -> value >= 0L
                ? DataResult.success(value)
                : DataResult.error(() -> key + " cannot be negative"))
                .parse(ops, encoded);
    }

    private static <T> DataResult<Optional<UUID>> readOptionalUuid(DynamicOps<T> ops,
                                                                    MapLike<T> map,
                                                                    String key) {
        T encoded = map.get(ops.createString(key));
        if (encoded == null) {
            return DataResult.success(Optional.empty());
        }
        return UUIDUtil.CODEC.parse(ops, encoded).map(value -> Optional.of(value));
    }

    private static <T> DataResult<Optional<BlockPos>> readOptionalBlockPos(DynamicOps<T> ops,
                                                                            MapLike<T> map,
                                                                            String key) {
        T encoded = map.get(ops.createString(key));
        if (encoded == null) {
            return DataResult.success(Optional.empty());
        }
        return BlockPos.CODEC.parse(ops, encoded).map(value -> Optional.of(value));
    }

    /** Returns whether this player is the village's appointed governor. */
    public boolean isGovernor(UUID playerId) {
        return playerId != null && playerId.equals(governorId);
    }

    /** Returns the UUID of the village's appointed governor, or {@code null} when ungoverned. */
    @Nullable
    public UUID getGovernorId() {
        return governorId;
    }

    /** Returns whether this player has registered as a governor candidate. */
    public boolean isGovernorCandidate(UUID playerId) {
        return playerId != null && playerId.equals(governorCandidateId);
    }

    @Nullable
    public UUID getGovernorCandidateId() {
        return governorCandidateId;
    }

    /** Appoints a governor and removes that player from the candidate pool. */
    public boolean setGovernor(@Nullable UUID playerId) {
        if (Objects.equals(governorId, playerId)) {
            return false;
        }
        governorId = playerId;
        if (playerId != null) {
            if (playerId.equals(governorCandidateId)) {
                governorCandidateId = null;
                governorCandidateAttackPlayerId = null;
                governorCandidateAttackBankPos = null;
                governorCandidateAttackMayorId = null;
                governorCandidateAttackGraceUntil = 0L;
            }
        }
        return true;
    }

    /** Registers a player as a candidate and starts the bank's attack grace period. */
    public boolean becomeGovernorCandidate(UUID playerId, int opinion, long gameTime) {
        if (playerId == null || governorCandidateId != null
                || !VillageRelationship.canBecomeGovernorCandidate(
                opinion, Config.governorCandidateOpinionThreshold)
                || isGovernor(playerId)) {
            return false;
        }
        if (gameTime < 0L) {
            throw new IllegalArgumentException("Game time cannot be negative");
        }
        governorCandidateId = playerId;
        governorCandidateAttackPlayerId = playerId;
        governorCandidateAttackBankPos = null;
        governorCandidateAttackMayorId = null;
        governorCandidateAttackGraceUntil = gameTime > Long.MAX_VALUE
                - GOVERNOR_CANDIDATE_ATTACK_GRACE_TICKS
                ? Long.MAX_VALUE
                : gameTime + GOVERNOR_CANDIDATE_ATTACK_GRACE_TICKS;
        return true;
    }

    /** Removes the current candidate, preserving the one-candidate invariant. */
    public boolean clearGovernorCandidate() {
        if (governorCandidateId == null) {
            return false;
        }
        governorCandidateId = null;
        governorCandidateAttackPlayerId = null;
        governorCandidateAttackBankPos = null;
        governorCandidateAttackMayorId = null;
        governorCandidateAttackGraceUntil = 0L;
        return true;
    }

    /** Binds the grace period to the bank and Mayor involved in this election. */
    public boolean bindGovernorCandidateAttackGrace(BlockPos bankPos, UUID mayorId) {
        if (governorCandidateId == null || bankPos == null || mayorId == null) {
            return false;
        }
        governorCandidateAttackPlayerId = governorCandidateId;
        governorCandidateAttackBankPos = bankPos.immutable();
        governorCandidateAttackMayorId = mayorId;
        return true;
    }

    /** Returns whether this exact bank, candidate, and Mayor have passed grace. */
    public boolean isGovernorCandidateAttackGraceElapsed(BlockPos bankPos, UUID playerId,
                                                          UUID mayorId, long gameTime) {
        if (!isGovernorCandidate(playerId)
                || !playerId.equals(governorCandidateAttackPlayerId)
                || bankPos == null
                || !bankPos.equals(governorCandidateAttackBankPos)
                || mayorId == null
                || !mayorId.equals(governorCandidateAttackMayorId)) {
            return false;
        }
        return governorCandidateAttackGraceUntil == 0L
                || gameTime >= governorCandidateAttackGraceUntil;
    }

    /** Ends grace when the current candidate acts against this exact bank and Mayor. */
    public boolean endGovernorCandidateAttackGrace(BlockPos bankPos, UUID playerId, UUID mayorId) {
        if (governorCandidateAttackGraceUntil == 0L
                || !isGovernorCandidate(playerId)
                || !playerId.equals(governorCandidateAttackPlayerId)
                || bankPos == null
                || !bankPos.equals(governorCandidateAttackBankPos)
                || mayorId == null
                || !mayorId.equals(governorCandidateAttackMayorId)) {
            return false;
        }
        governorCandidateAttackGraceUntil = 0L;
        return true;
    }

    /** Resolves the viewer's relationship using the current server-authoritative opinion. */
    public VillageRelationship getPlayerRelationship(ServerLevel level, Player player) {
        int opinion = getVillageOpinion(level, player);
        return VillageRelationship.resolve(opinion, Config.governorHostileOpinionThreshold,
                Config.governorCandidateOpinionThreshold, isGovernor(player.getUUID()),
                isGovernorCandidate(player.getUUID()));
    }

    /**
     * Calculates "Village Opinion of You" as the rounded average of the
     * current villagers' vanilla reputations plus this player's persistent
     * village-action modifier.
     */
    public int getVillageOpinion(ServerLevel level, Player player) {
        return VillageOpinionCache.get(level, this, player);
    }

    /** Computes live opinion without entering the per-tick cache. */
    int calculateVillageOpinion(ServerLevel level, Player player) {
        List<Villager> villagers = level.getEntitiesOfClass(
                Villager.class, boundingBox,
                villager -> villager.isAlive() && members.containsKey(villager.getUUID()));
        if (villagers.isEmpty()) {
            return getOpinionModifier(player.getUUID());
        }

        int total = 0;
        for (Villager villager : villagers) {
            total += villager.getPlayerReputation(player);
        }
        int average = Math.round(total / (float) villagers.size());
        return average + getOpinionModifier(player.getUUID());
    }

    // Block-to-profession mapping

    private static final Map<Class<? extends Block>, String> WORKSTATION_BLOCKS = new IdentityHashMap<>();
    static {
        WORKSTATION_BLOCKS.put(BlastFurnaceBlock.class, "Armorer");
        WORKSTATION_BLOCKS.put(BrewingStandBlock.class, "Cleric");
        WORKSTATION_BLOCKS.put(CartographyTableBlock.class, "Cartographer");
        WORKSTATION_BLOCKS.put(ComposterBlock.class, "Farmer");
        WORKSTATION_BLOCKS.put(BarrelBlock.class, "Fisherman");
        WORKSTATION_BLOCKS.put(FletchingTableBlock.class, "Fletcher");
        WORKSTATION_BLOCKS.put(LecternBlock.class, "Librarian");
        WORKSTATION_BLOCKS.put(StonecutterBlock.class, "Mason");
        WORKSTATION_BLOCKS.put(LoomBlock.class, "Shepherd");
        WORKSTATION_BLOCKS.put(SmithingTableBlock.class, "Toolsmith");
        WORKSTATION_BLOCKS.put(SmokerBlock.class, "Butcher");
        WORKSTATION_BLOCKS.put(GrindstoneBlock.class, "Weaponsmith");
        WORKSTATION_BLOCKS.put(CauldronBlock.class, "Leatherworker");
        WORKSTATION_BLOCKS.put(LayeredCauldronBlock.class, "Leatherworker");
        // Village infrastructure blocks tracked as special POIs
        WORKSTATION_BLOCKS.put(BankBlock.class, "Bank");
        WORKSTATION_BLOCKS.put(VillageManagerBlock.class, "Village Ledger");
    }

    /** Returns the profession name for a workstation block class, or null. */
    public static String getWorkstationType(Block block) {
        return WORKSTATION_BLOCKS.get(block.getClass());
    }

    /** Returns true if the block is a bed head part. */
    public static boolean isBedHead(BlockState state) {
        return state.getBlock() instanceof BedBlock
                && state.hasProperty(BedBlock.PART)
                && state.getValue(BedBlock.PART) == BedPart.HEAD;
    }

    /** Returns true only for the lower half, so a two-block door is counted once. */
    public static boolean isDoorBase(BlockState state) {
        return state.getBlock() instanceof DoorBlock
                && state.hasProperty(DoorBlock.HALF)
                && state.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER;
    }

    /** Converts either half of a door to its canonical lower-half position. */
    public static BlockPos doorBasePos(BlockPos pos, BlockState state) {
        return state.getBlock() instanceof DoorBlock
                && state.hasProperty(DoorBlock.HALF)
                && state.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER
                ? pos.below()
                : pos;
    }

    /** Palette-level filter used to avoid visiting sections that cannot affect a full scan. */
    /**
     * True only once the chunk has finished loading. {@code Level#hasChunk} is also true
     * for a ticketed chunk that is still generating, and reading a block from it then
     * waits for that generation on the server thread.
     */
    private static boolean isChunkReady(ServerLevel level, int chunkX, int chunkZ) {
        return level.getChunkSource().getChunkNow(chunkX, chunkZ) != null;
    }

    private static boolean isFullScanCandidate(BlockState state) {
        Block block = state.getBlock();
        return block instanceof BedBlock
                || WORKSTATION_BLOCKS.containsKey(block.getClass())
                || block instanceof FarmBlock
                || block instanceof DoorBlock
                || state.is(Blocks.BELL)
                || state.is(Blocks.DIRT_PATH)
                || block instanceof VillageManagerBlock
                || block instanceof BankBlock;
    }

    // Full scan (initial or manual)

    /**
     * Performs a complete scan of the bounding box, rebuilding the bed,
     * job-site, farmland, and door caches from scratch. Called once on first access
     * and on manual re-scan requests.
     */
    public void fullScan(ServerLevel level) {
        beginFullScan();
        while (!processFullScan(level, Integer.MAX_VALUE)) {
            // The synchronous compatibility entry point is only for tests and controlled setup.
        }
        completeFullScan();
    }

    /** Starts a full scan without mutating the published caches until it completes. */
    public void beginFullScan() {
        beginFullScan(!cacheInitialized);
    }

    /**
     * Starts a scan with an explicit traversal mode. Adaptive traversal is intended only
     * for rebuilding an uninitialized cache; manual expanded-bounds rescans stay exhaustive.
     */
    public void beginFullScan(boolean adaptiveInitialScan) {
        Set<BlockPos> knownDoorPositions = new HashSet<>(doorRegistry);
        knownDoorPositions.addAll(missingDoorRegistry);
        EmeraldCapitalism.LOGGER.debug(
                "[ECAP][DoorCache] SCAN begin village={} adaptive={} cacheInitialized={} knownDoors={} missingDoors={} bounds={}",
                villageId, adaptiveInitialScan, cacheInitialized, knownDoorPositions.size(),
                missingDoorRegistry.size(), boundingBox);
        FullScanState state = new FullScanState(
                boundingBox,
                bellPosition,
                initialScanAnchorBounds,
                farmlandRegistry,
                knownDoorPositions,
                adaptiveInitialScan
        );
        if (adaptiveInitialScan) {
            // Generated farms are registered as they are placed. Keep those authoritative
            // anchors even when their chunks are temporarily unavailable during this scan.
            state.farmland.addAll(farmlandRegistry);
        }
        fullScanState = state;
        fullScanCompletionPending = true;
    }

    /**
     * Processes at most {@code blockBudget} scan work units. A unit is either one inspected
     * block or one skipped vertical section slice whose palette has no relevant block state.
     *
     * @return true when the scan has completed and its results were published
     */
    public boolean processFullScan(ServerLevel level, int blockBudget) {
        return processFullScan(level, blockBudget, null);
    }

    /**
     * Processes a full-scan slice, optionally allowing adaptive initial scans to wait for a
     * bounded asynchronous chunk request. Manual and initialized-cache scans never use the pool.
     */
    public boolean processFullScan(
            ServerLevel level,
            int blockBudget,
            @Nullable InitialVillageScanChunkLoadPool chunkLoadPool
    ) {
        if (fullScanState == null) {
            beginFullScan();
        }

        FullScanState state = fullScanState;
        state.beginSlice();
        prefetchAdaptiveChunks(chunkLoadPool, state);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int budgetUnits = 0;
        while (budgetUnits < blockBudget) {
            pos.set(state.x, state.y, state.z);
            LevelChunk chunk = level.getChunkSource().getChunkNow(state.chunkX, state.chunkZ);
            if (chunk == null) {
                if (chunkLoadPool != null && state.adaptivePlan != null) {
                    InitialVillageScanChunkLoadPool.Availability availability = chunkLoadPool.ensureAvailable(
                            villageId,
                            state.chunkX,
                            state.chunkZ
                    );
                    if (availability == InitialVillageScanChunkLoadPool.Availability.WAITING) {
                        return false;
                    }
                    if (availability == InitialVillageScanChunkLoadPool.Availability.BATCH_LIMIT) {
                        if (chunkLoadPool.beginNextBatch(villageId)) {
                            prefetchAdaptiveChunks(chunkLoadPool, state);
                        }
                        return false;
                    }
                    if (availability == InitialVillageScanChunkLoadPool.Availability.AVAILABLE
                            && isChunkReady(level, state.chunkX, state.chunkZ)) {
                        continue;
                    }

                    // Do not publish an adaptive initial scan that skipped an unloaded
                    // chunk. Its result would be incomplete, and shrinkToFit() would
                    // permanently discard the part of the village in that chunk.
                    state.encounteredUnavailableChunk = true;
                }

                releaseTemporaryChunk(chunkLoadPool, state.chunkX, state.chunkZ);
                if (state.skipUnloadedChunkColumn()) {
                    if (chunkLoadPool != null
                            && state.adaptivePlan != null
                            && state.encounteredUnavailableChunk) {
                        // Start a fresh pass after the pool has had a chance to load
                        // another bounded set of chunks. Keeping the cache uninitialized
                        // prevents an incomplete pass from becoming authoritative.
                        chunkLoadPool.finishScan(villageId);
                        beginFullScan(true);
                        return false;
                    }
                    return publishFullScan(level, state);
                }
                continue;
            }

            if (!state.currentSectionMayContainCandidates(chunk)) {
                budgetUnits++;
                int scannedChunkX = state.chunkX;
                int scannedChunkZ = state.chunkZ;
                if (state.skipCurrentSectionColumn()) {
                    releaseTemporaryChunk(chunkLoadPool, scannedChunkX, scannedChunkZ);
                    return publishFullScan(level, state);
                }
                if (state.chunkX != scannedChunkX || state.chunkZ != scannedChunkZ) {
                    releaseTemporaryChunk(chunkLoadPool, scannedChunkX, scannedChunkZ);
                    prefetchAdaptiveChunks(chunkLoadPool, state);
                }
                continue;
            }

            BlockState blockState = chunk.getBlockState(pos);
            boolean interesting = false;
            if (isBedHead(blockState)) {
                state.beds.add(pos.immutable());
                interesting = true;
            }
            String jobType = WORKSTATION_BLOCKS.get(blockState.getBlock().getClass());
            if (jobType != null) {
                state.jobSites.put(pos.immutable(), jobType);
                interesting = true;
            }
            if (blockState.getBlock() instanceof FarmBlock) {
                state.farmland.add(pos.immutable());
                BlockPos cropPos = pos.above();
                if (isMatureCropOnFarmland(level, cropPos)) {
                    state.matureCrops.add(cropPos.immutable());
                }
                interesting = true;
            }
            if (doorRepairEnabled && isDoorBase(blockState)) {
                BlockPos immutablePos = pos.immutable();
                state.doors.add(immutablePos);
                state.doorPlacements.put(immutablePos, DoorPlacement.fromState(blockState));
                interesting = true;
            }
            Block block = blockState.getBlock();
            if (blockState.is(Blocks.BELL)
                    || blockState.is(Blocks.DIRT_PATH)
                    || block instanceof VillageManagerBlock
                    || block instanceof BankBlock) {
                interesting = true;
            }
            if (interesting) {
                state.markCurrentChunkInteresting();
            }
            budgetUnits++;
            int scannedChunkX = state.chunkX;
            int scannedChunkZ = state.chunkZ;
            if (state.advance()) {
                releaseTemporaryChunk(chunkLoadPool, scannedChunkX, scannedChunkZ);
                return publishFullScan(level, state);
            }
            if (state.chunkX != scannedChunkX || state.chunkZ != scannedChunkZ) {
                releaseTemporaryChunk(chunkLoadPool, scannedChunkX, scannedChunkZ);
                prefetchAdaptiveChunks(chunkLoadPool, state);
            }
        }
        return false;
    }

    private void prefetchAdaptiveChunks(
            @Nullable InitialVillageScanChunkLoadPool chunkLoadPool,
            FullScanState state
    ) {
        if (chunkLoadPool != null && state.adaptivePlan != null) {
            chunkLoadPool.prefetch(villageId, state.upcomingChunks(INITIAL_SCAN_PREFETCH_WINDOW));
        }
    }

    private void releaseTemporaryChunk(
            @Nullable InitialVillageScanChunkLoadPool chunkLoadPool,
            int chunkX,
            int chunkZ
    ) {
        if (chunkLoadPool != null) {
            chunkLoadPool.release(villageId, chunkX, chunkZ);
        }
    }

    private boolean publishFullScan(ServerLevel level, FullScanState state) {
        cachedBedPositions.clear();
        cachedBedPositions.addAll(state.beds);
        cachedJobSitePositions.clear();
        cachedJobSitePositions.putAll(state.jobSites);
        farmlandRegistry.clear();
        farmlandRegistry.addAll(state.farmland);
        Set<BlockPos> previouslyKnownDoors = new HashSet<>(doorRegistry);
        doorRegistry.clear();
        doorRegistry.addAll(state.doors);
        missingDoorRegistry.addAll(previouslyKnownDoors);
        missingDoorRegistry.removeAll(state.doors);
        missingDoorRegistry.removeIf(pos -> !containsPos(boundingBox, pos));
        doorPlacements.putAll(state.doorPlacements);
        Set<BlockPos> trackedDoorPositions = new HashSet<>(doorRegistry);
        trackedDoorPositions.addAll(missingDoorRegistry);
        doorPlacements.keySet().retainAll(trackedDoorPositions);
        claimedDoorPositions.retainAll(missingDoorRegistry);
        reconcileRepairQueue(level);
        int matureCropsAdded = 0;
        for (BlockPos position : state.matureCrops) {
            if (addMatureCropWork(position, level.getGameTime())) {
                matureCropsAdded++;
            }
        }
        if (matureCropsAdded > 0) {
            EmeraldCapitalism.LOGGER.info(
                    "[ECAP][CropQueue] SCAN indexed {} already-mature crops village={} gameTime={}",
                    matureCropsAdded, villageId, level.getGameTime());
        }
        cacheInitialized = true;
        fullScanState = null;
        shrinkToFit();
        EmeraldCapitalism.LOGGER.info(
                "[ECAP][DoorCache] SCAN published village={} doors={} missingDoors={} beds={} jobSites={} bounds={}",
                villageId, doorRegistry.size(), missingDoorRegistry.size(), cachedBedPositions.size(),
                cachedJobSitePositions.size(), boundingBox);
        return true;
    }

    public boolean isFullScanInProgress() {
        return fullScanState != null || fullScanCompletionPending;
    }

    /** Marks the full scan complete after its budgeted villager refresh has finished. */
    public void completeFullScan() {
        fullScanCompletionPending = false;
    }

    // Verify (cheap periodic check)

    /**
     * Verifies that all cached positions still contain the expected block.
     * Removes any that have been destroyed or replaced. This is O(N) where
     * N is the number of cached beds + job sites (typically 10–30), not the
     * bounding box volume.
     * @return true when this persistent record was changed.
     */
    public boolean verify(ServerLevel level) {
        return verifyLoaded(level, Integer.MAX_VALUE).changed();
    }

    /** Result of one bounded pass over the loaded portion of the block cache. */
    public record VerificationResult(boolean changed, int positionsChecked) {
    }

    /**
     * Verifies at most {@code budget} cached positions without loading chunks.
     * Positions in unloaded chunks remain cached for a later pass.
     */
    public VerificationResult verifyLoaded(ServerLevel level, int budget) {
        if (!cacheInitialized) {
            return new VerificationResult(false, 0);
        }
        if (budget <= 0) {
            return new VerificationResult(false, 0);
        }

        List<BlockPos> beds = new ArrayList<>(cachedBedPositions);
        List<Map.Entry<BlockPos, String>> jobSites = new ArrayList<>(cachedJobSitePositions.entrySet());
        List<BlockPos> doors = doorRepairEnabled ? new ArrayList<>(doorRegistry) : List.of();
        int total = beds.size() + jobSites.size() + doors.size();
        if (total == 0) {
            verificationCursor = 0;
            return new VerificationResult(false, 0);
        }

        int start = Math.floorMod(verificationCursor, total);
        int checks = Math.min(budget, total);
        boolean changed = false;
        for (int offset = 0; offset < checks; offset++) {
            int index = (start + offset) % total;
            if (index < beds.size()) {
                BlockPos pos = beds.get(index);
                if (isChunkReady(level, pos.getX() >> 4, pos.getZ() >> 4)
                        && !isBedHead(level.getBlockState(pos))) {
                    changed |= cachedBedPositions.remove(pos);
                }
                continue;
            }

            index -= beds.size();
            if (index < jobSites.size()) {
                Map.Entry<BlockPos, String> entry = jobSites.get(index);
                BlockPos pos = entry.getKey();
                if (isChunkReady(level, pos.getX() >> 4, pos.getZ() >> 4)) {
                    BlockState state = level.getBlockState(pos);
                    String type = WORKSTATION_BLOCKS.get(state.getBlock().getClass());
                    if (type == null) {
                        changed |= cachedJobSitePositions.remove(pos) != null;
                    }
                }
                continue;
            }

            BlockPos pos = doors.get(index - jobSites.size());
            if (isChunkReady(level, pos.getX() >> 4, pos.getZ() >> 4)) {
                BlockState liveState = level.getBlockState(pos);
                if (!isDoorBase(liveState) && doorRegistry.remove(pos)) {
                    missingDoorRegistry.add(pos.immutable());
                    changed = true;
                    EmeraldCapitalism.LOGGER.info(
                            "[ECAP][DoorCache] VERIFY found missing door village={} base={} liveState={} missingCount={}",
                            villageId, pos, liveState, missingDoorRegistry.size());
                }
            }
        }
        verificationCursor = (start + checks) % total;
        return new VerificationResult(changed, checks);
    }

    // Event-driven cache updates

    /**
     * Called when a player places a block inside this village's bounding box.
     * If the block is a bed head or workstation, it is added to the cache.
     */
    public void onBlockPlaced(BlockPos pos, BlockState state) {
        if (!cacheInitialized && fullScanState == null) {
            if (state.getBlock() instanceof DoorBlock) {
                EmeraldCapitalism.LOGGER.debug(
                        "[ECAP][DoorCache] PLACE ignored before cache initialization village={} pos={} state={}",
                        villageId, pos, state);
            }
            return;
        }
        if (isBedHead(state)) {
            if (cacheInitialized) cachedBedPositions.add(pos.immutable());
            if (fullScanState != null) fullScanState.beds.add(pos.immutable());
        }
        String jobType = WORKSTATION_BLOCKS.get(state.getBlock().getClass());
        if (jobType != null) {
            if (cacheInitialized) cachedJobSitePositions.put(pos.immutable(), jobType);
            if (fullScanState != null) fullScanState.jobSites.put(pos.immutable(), jobType);
        }
        if (doorRepairEnabled && state.getBlock() instanceof DoorBlock) {
            BlockPos basePos = doorBasePos(pos, state);
            boolean wasMissing = missingDoorRegistry.contains(basePos);
            boolean added = addDoor(basePos, state);
            EmeraldCapitalism.LOGGER.debug(
                    "[ECAP][DoorCache] PLACE applied village={} pos={} base={} added={} wasMissing={} doors={} missing={}",
                    villageId, pos, basePos, added, wasMissing, doorRegistry.size(), missingDoorRegistry.size());
        }
    }

    /**
     * Called when a player breaks a block inside this village's bounding box.
     * Removes the position from whichever cache it belongs to.
     */
    public void onBlockRemoved(BlockPos pos) {
        if (!cacheInitialized && fullScanState == null) {
            return;
        }
        if (cacheInitialized) {
            cachedBedPositions.remove(pos);
            cachedJobSitePositions.remove(pos);
            boolean directDoorMissing = markDoorMissing(pos);
            boolean lowerDoorMissing = markDoorMissing(pos.below());
            if (directDoorMissing || lowerDoorMissing) {
                EmeraldCapitalism.LOGGER.info(
                        "[ECAP][DoorCache] BREAK applied village={} pos={} directMissing={} lowerMissing={} doors={} missing={}",
                        villageId, pos, directDoorMissing, lowerDoorMissing,
                        doorRegistry.size(), missingDoorRegistry.size());
            }
        }
        if (fullScanState != null) {
            fullScanState.beds.remove(pos);
            fullScanState.jobSites.remove(pos);
            fullScanState.doors.remove(pos);
            fullScanState.doors.remove(pos.below());
            fullScanState.doorPlacements.remove(pos);
            fullScanState.doorPlacements.remove(pos.below());
        }
    }

    /** Returns the materialized non-empty work cells owned by this village. */
    public Collection<VillageWorkCell> getWorkCells() {
        return Collections.unmodifiableCollection(workCells.values());
    }

    /** Returns a materialized cell for a position, or {@code null} when it is empty or out of bounds. */
    @Nullable
    public VillageWorkCell getWorkCell(BlockPos position) {
        Objects.requireNonNull(position, "position");
        if (!containsPos(boundingBox, position)) {
            return null;
        }
        return workCells.get(VillageWorkCell.Key.from(position));
    }

    /** Returns the current village-edge view of a cell's stable chunk-aligned rectangle. */
    public AABB getWorkCellBounds(VillageWorkCell.Key key) {
        Objects.requireNonNull(key, "key");
        return new VillageWorkCell(key).getBounds(boundingBox);
    }

    public int getPendingRepairCount() {
        return repairQueue.size();
    }

    public int getPendingCropWorkCount() {
        return matureCropWorkQueue.size();
    }

    public SaplingSpots getSaplingSpots() {
        return saplingSpots;
    }

    public ClaimLedger getClaimLedger() {
        return claimLedger;
    }

    /** The village's lumbermill furnace pool. Callers: the lumberjack's furnace production. */
    public FurnacePool getFurnacePool(long gameTime) {
        if (furnacePool == null) {
            furnacePool = new FurnacePool(villageId, claimLedger, gameTime);
        }
        return furnacePool;
    }

    /**
     * Offers a furnace to the pool. The village validates it: it must be a furnace
     * block inside this village's bounds and inside a generated lumbermill's
     * footprint. A sighting by a lumberjack's tree scan, a block event, the
     * placer, and the reconciliation below all pass through here.
     */
    public boolean acceptFurnaceSighting(ServerLevel level, BlockPos pos) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(pos, "pos");
        if (!containsPos(boundingBox, pos)
                || !VillageRegistryData.get(level).isInLumbermillFootprint(pos)) {
            return false;
        }
        BlockState state = BankEmployeeLookup.getLoadedBlockState(level, pos);
        return state != null && state.is(Blocks.FURNACE)
                && getFurnacePool(level.getGameTime()).addFurnace(pos.asLong());
    }

    /** Whether the pool has been read from the loaded lumbermill chunks at least once. */
    public boolean hasReconciledFurnacePool() {
        return lastFurnaceReconcileTick != Long.MIN_VALUE;
    }

    /** A furnace was broken or replaced: its claim is dropped and its owner rejoins the queue. */
    public void onFurnaceRemoved(ServerLevel level, BlockPos pos) {
        if (furnacePool != null) {
            furnacePool.removeFurnace(pos.asLong(), level.getGameTime());
        }
    }

    /**
     * Reads the block entities of loaded lumbermill chunks, no more often than
     * every 100 ticks per village, adds furnaces the pool does not know, and drops
     * pool furnaces that are gone from chunks that are loaded. Unloaded chunks are
     * left alone.
     */
    public void reconcileFurnacePool(ServerLevel level) {
        long now = level.getGameTime();
        if (lastFurnaceReconcileTick != Long.MIN_VALUE && now - lastFurnaceReconcileTick < 100L) {
            return;
        }
        lastFurnaceReconcileTick = now;
        VillageRegistryData data = VillageRegistryData.get(level);
        Set<Long> present = new HashSet<>();
        for (BoundingBox footprint : data.getLumbermillFootprints()) {
            for (int chunkX = footprint.minX() >> 4; chunkX <= footprint.maxX() >> 4; chunkX++) {
                for (int chunkZ = footprint.minZ() >> 4; chunkZ <= footprint.maxZ() >> 4; chunkZ++) {
                    LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
                    if (chunk == null) {
                        continue;
                    }
                    for (BlockPos pos : chunk.getBlockEntitiesPos()) {
                        if (footprint.isInside(pos) && containsPos(boundingBox, pos)
                                && chunk.getBlockEntity(pos) instanceof FurnaceBlockEntity
                                && !chunk.getBlockEntity(pos).isRemoved()) {
                            present.add(pos.asLong());
                            getFurnacePool(now).addFurnace(pos.asLong());
                        }
                    }
                }
            }
        }
        if (furnacePool == null) {
            return;
        }
        for (long packed : furnacePool.furnaces()) {
            BlockPos pos = BlockPos.of(packed);
            if (!present.contains(packed)
                    && level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null) {
                furnacePool.removeFurnace(packed, now);
            }
        }
    }

    /**
     * A lumberjack died, unloaded, or changed profession: its furnace claim passes
     * to the village (the furnace stays reserved) and its other claims are released.
     */
    public void releaseLumberjackClaims(UUID villagerId) {
        if (furnacePool != null) {
            furnacePool.handToVillage(villagerId);
        }
        claimLedger.releaseOwner(villagerId, FurnacePool.PROFESSION);
    }

    /** Returns the transient loaded farmer roster owned by this village. */
    public Set<UUID> getFarmerRoster() {
        return Collections.unmodifiableSet(farmerRoster);
    }

    /**
     * Adds or removes one loaded villager from this village's farmer roster.
     * Position is sampled only at lifecycle/reconciliation boundaries; the
     * roster does not maintain an exact per-tick position index.
     */
    public boolean refreshFarmerRoster(Villager villager) {
        Objects.requireNonNull(villager, "villager");
        if (isEligibleFarmer(villager)) {
            return farmerRoster.add(villager.getUUID());
        }
        return removeFarmerFromRoster(villager.getUUID());
    }

    /** Removes a farmer and any leases that still point at that entity. */
    public boolean removeFarmerFromRoster(UUID farmerId) {
        Objects.requireNonNull(farmerId, "farmerId");
        boolean changed = farmerRoster.remove(farmerId);
        for (VillageWorkCell cell : workCells.values()) {
            changed |= releaseLeaseAndClaims(cell, farmerId);
        }
        return changed;
    }

    /** Clears transient roster and lease state when the owning level unloads. */
    public void clearTransientFarmerAssignments() {
        farmerRoster.clear();
        for (VillageWorkCell cell : workCells.values()) {
            VillageWorkCell.WorkLease lease = cell.getActiveLease();
            if (lease != null) {
                releaseClaimsForLease(cell, lease);
            }
            cell.clearTransientLeaseState();
        }
        claimedPositions.clear();
        claimedMatureCropPositions.clear();
    }

    /** Releases a farmer's active cell lease without removing the roster entry. */
    public boolean releaseWorkLease(UUID farmerId, BlockPos workPosition) {
        Objects.requireNonNull(farmerId, "farmerId");
        Objects.requireNonNull(workPosition, "workPosition");
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(workPosition));
        return cell != null && releaseLeaseAndClaims(cell, farmerId);
    }

    /** Extends an active lease while its farmer is still making progress. */
    public boolean renewWorkLease(UUID farmerId, BlockPos workPosition, long gameTime) {
        Objects.requireNonNull(farmerId, "farmerId");
        Objects.requireNonNull(workPosition, "workPosition");
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(workPosition));
        return cell != null && cell.renewLease(farmerId, gameTime, FARMER_WORK_LEASE_TICKS);
    }

    /** Reports a pathing failure and leaves the cell ready for later reassignment. */
    public boolean reportWorkLeaseFailure(UUID farmerId, BlockPos workPosition, long gameTime) {
        Objects.requireNonNull(farmerId, "farmerId");
        Objects.requireNonNull(workPosition, "workPosition");
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(workPosition));
        if (cell == null) {
            return false;
        }
        VillageWorkCell.WorkLease lease = cell.getActiveLease();
        if (lease == null || !lease.farmerId().equals(farmerId)) {
            return false;
        }
        releaseClaimsForLease(cell, lease);
        return cell.recordLeaseFailure(farmerId, gameTime, FARMER_WORK_RETRY_TICKS);
    }

    /** Returns the cell currently leased to a farmer, if any. */
    @Nullable
    public VillageWorkCell getWorkCellLeasedTo(UUID farmerId) {
        Objects.requireNonNull(farmerId, "farmerId");
        for (VillageWorkCell cell : workCells.values()) {
            VillageWorkCell.WorkLease lease = cell.getActiveLease();
            if (lease != null && lease.farmerId().equals(farmerId)) {
                return cell;
            }
        }
        return null;
    }

    /** Checks whether a farmer owns the lease covering a particular work position. */
    public boolean hasWorkLease(UUID farmerId, BlockPos workPosition) {
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(workPosition));
        VillageWorkCell.WorkLease lease = cell == null ? null : cell.getActiveLease();
        return lease != null && lease.farmerId().equals(farmerId);
    }

    /**
     * Assigns ready cells to loaded farmers using only the village roster and
     * bounded entity-section queries around each ready cell.
     */
    public int dispatchFarmerWork(ServerLevel level, long gameTime) {
        Objects.requireNonNull(level, "level");
        pruneFarmerRoster(level);

        // Vanilla HarvestFarmland can consume a queued crop before a separate
        // queue consumer reaches it. Revalidate queued crops before assigning
        // a cell lease so stale entries cannot become custom work targets.
        for (VillageWorkCell cell : new ArrayList<>(workCells.values())) {
            for (BlockPos position : new ArrayList<>(cell.getMatureCropWorkPositions())) {
                validateMatureCropWork(level, position);
            }
        }

        List<VillageWorkCell> readyCells = new ArrayList<>();
        Map<VillageWorkCell, List<Villager>> nearbyFarmersByCell = new HashMap<>();
        for (VillageWorkCell cell : workCells.values()) {
            if (cell.isEmpty()) {
                continue;
            }
            if (cell.getWorkReadySince() == Long.MIN_VALUE) {
                cell.markWorkReady(gameTime);
            }
            VillageWorkCell.WorkLease lease = cell.getActiveLease();
            if (lease != null && lease.isExpired(gameTime)) {
                releaseLeaseAndClaims(cell, lease.farmerId());
                lease = null;
            }
            if (lease != null && !farmerRoster.contains(lease.farmerId())) {
                releaseLeaseAndClaims(cell, lease.farmerId());
            }
            if (cell.canLease(gameTime)) {
                List<Villager> nearbyFarmers = refreshNearbyFarmers(level, cell);
                if (!nearbyFarmers.isEmpty()) {
                    readyCells.add(cell);
                    nearbyFarmersByCell.put(cell, nearbyFarmers);
                }
            }
        }

        readyCells.sort(Comparator
                .comparingInt(VillageWorkCell::getPendingWorkCount).reversed()
                .thenComparingLong(cell -> -workAge(cell, gameTime))
                .thenComparing(cell -> cell.getKey().chunkX())
                .thenComparing(cell -> cell.getKey().chunkZ()));

        int assigned = 0;
        for (VillageWorkCell cell : readyCells) {
            Villager farmer = selectFarmerForCell(cell, nearbyFarmersByCell.get(cell));
            if (farmer == null) {
                continue;
            }
            cell.assignLease(farmer.getUUID(), gameTime, FARMER_WORK_LEASE_TICKS);
            EmeraldCapitalism.LOGGER.debug(
                    "[ECAP][FarmerWork] LEASE village={} farmer={} cell={} repairs={} crops={} gameTime={}",
                    villageId, farmer.getUUID(), cell.getKey(), cell.getPendingRepairCount(),
                    cell.getPendingCropWorkCount(), gameTime);
            assigned++;
        }
        return assigned;
    }

    /**
     * Ensures the caller can make progress when a goal runs before the next
     * manager dispatch slice. This still selects through the same roster and
     * cell lease path; it never scans all villagers in the level.
     */
    public boolean ensureFarmerWorkLease(ServerLevel level, Villager farmer, long gameTime) {
        if (!isEligibleFarmer(farmer)) {
            return false;
        }
        refreshFarmerRoster(farmer);
        if (getWorkCellLeasedTo(farmer.getUUID()) != null) {
            return true;
        }
        dispatchFarmerWork(level, gameTime);
        return getWorkCellLeasedTo(farmer.getUUID()) != null;
    }

    private long workAge(VillageWorkCell cell, long gameTime) {
        long readySince = cell.getWorkReadySince();
        return readySince == Long.MIN_VALUE ? 0L : Math.max(0L, gameTime - readySince);
    }

    private List<Villager> refreshNearbyFarmers(ServerLevel level, VillageWorkCell cell) {
        List<Villager> nearbyFarmers = new ArrayList<>();
        AABB queryBounds = getWorkCellBounds(cell.getKey()).inflate(
                FARMER_CELL_QUERY_PADDING, 0.0D, FARMER_CELL_QUERY_PADDING);
        for (Villager villager : level.getEntitiesOfClass(Villager.class, queryBounds,
                this::isEligibleFarmer)) {
            farmerRoster.add(villager.getUUID());
            nearbyFarmers.add(villager);
        }
        return nearbyFarmers;
    }

    @Nullable
    private Villager selectFarmerForCell(VillageWorkCell cell, List<Villager> nearbyFarmers) {
        List<FarmerCandidate> candidates = new ArrayList<>();
        for (Villager farmer : nearbyFarmers) {
            UUID farmerId = farmer.getUUID();
            if (getWorkCellLeasedTo(farmerId) != null || !isAvailableForCustomWork(farmer)) {
                continue;
            }

            BlockPos workPosition = nearestPendingWorkPosition(cell, farmer.blockPosition());
            if (workPosition == null) {
                continue;
            }
            double distance = farmer.blockPosition().distSqr(workPosition);
            // The work goals deliberately select queued positions within 32
            // blocks. Do not lease a cell to a farmer found by the padded
            // entity query when none of that cell's pending positions is in
            // the goal's selection range.
            if (distance > FARMER_WORK_MAX_RANGE_SQ) {
                continue;
            }
            boolean reachable = workPosition == null
                    || VillagerNavigationTargets.findReachableTarget(farmer, workPosition, 2) != null;
            candidates.add(new FarmerCandidate(farmer, reachable, distance));
        }
        return candidates.stream()
                .sorted(Comparator.comparing(FarmerCandidate::reachable).reversed()
                        .thenComparingDouble(FarmerCandidate::distance)
                        .thenComparing(candidate -> candidate.farmer().getUUID().toString()))
                .map(FarmerCandidate::farmer)
                .findFirst()
                .orElse(null);
    }

    @Nullable
    private BlockPos nearestPendingWorkPosition(VillageWorkCell cell, BlockPos origin) {
        BlockPos nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (BlockPos position : cell.getFarmlandRepairPositions()) {
            double distance = origin.distSqr(position);
            if (distance < nearestDistance) {
                nearest = position;
                nearestDistance = distance;
            }
        }
        for (BlockPos position : cell.getMatureCropWorkPositions()) {
            double distance = origin.distSqr(position);
            if (distance < nearestDistance) {
                nearest = position;
                nearestDistance = distance;
            }
        }
        return nearest;
    }

    /** Leaves farmers at or walking to their assigned job site for vanilla work. */
    private boolean isAvailableForCustomWork(Villager farmer) {
        if (!(farmer.level() instanceof ServerLevel level)) {
            return false;
        }
        if (farmer.getBrain().hasMemoryValue(MemoryModuleType.INTERACTION_TARGET)
                || farmer.getBrain().hasMemoryValue(MemoryModuleType.BREED_TARGET)) {
            return false;
        }
        GlobalPos jobSite = farmer.getBrain().getMemory(MemoryModuleType.JOB_SITE).orElse(null);
        if (jobSite == null || jobSite.dimension() != level.dimension()) {
            return true;
        }
        Long lastWorkedAtPoi = farmer.getBrain().getMemory(MemoryModuleType.LAST_WORKED_AT_POI).orElse(null);
        if (lastWorkedAtPoi != null && level.getGameTime() - lastWorkedAtPoi <= 1L) {
            return false;
        }
        WalkTarget walkTarget = farmer.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
        return walkTarget == null
                || !walkTarget.getTarget().currentBlockPosition().equals(jobSite.pos())
                || jobSite.pos().closerToCenterThan(farmer.position(), 1.73D);
    }

    private void pruneFarmerRoster(ServerLevel level) {
        Iterator<UUID> iterator = farmerRoster.iterator();
        while (iterator.hasNext()) {
            UUID farmerId = iterator.next();
            if (!(level.getEntity(farmerId) instanceof Villager farmer) || !isEligibleFarmer(farmer)) {
                iterator.remove();
                for (VillageWorkCell cell : workCells.values()) {
                    releaseLeaseAndClaims(cell, farmerId);
                }
            }
        }
    }

    private boolean isEligibleFarmer(Villager villager) {
        return villager.isAlive()
                && !villager.isRemoved()
                && !villager.isBaby()
                && villager.getVillagerData().getProfession() == VillagerProfession.FARMER
                && hasMember(villager.getUUID())
                && containsPos(boundingBox, villager.blockPosition())
                && !isBankEmployee(villager);
    }

    /**
     * Bank employment excludes a villager from queued farmer work. Roster refresh,
     * nearby-farmer selection, and lease assignment all go through
     * {@link #isEligibleFarmer}, so this one check covers all three.
     */
    private boolean isBankEmployee(Villager villager) {
        return villager.level() instanceof ServerLevel level
                && BankEmployeeLookup.isEmployeeOfVillageBank(level, this, villager.getUUID());
    }

    private record FarmerCandidate(Villager farmer, boolean reachable, double distance) {
    }

    /** Adds mature-crop work without introducing claims or farmer assignment state. */
    public boolean addMatureCropWork(BlockPos position) {
        return addMatureCropWork(position, 0L);
    }

    /** Adds mature-crop work and records when its cell became ready. */
    public boolean addMatureCropWork(BlockPos position, long gameTime) {
        Objects.requireNonNull(position, "position");
        if (!containsPos(boundingBox, position)) {
            return false;
        }
        BlockPos immutablePosition = position.immutable();
        VillageWorkCell cell = workCells.computeIfAbsent(
                VillageWorkCell.Key.from(immutablePosition), VillageWorkCell::new);
        cell.markWorkReady(gameTime);
        cell.addMatureCropWork(immutablePosition);
        return matureCropWorkQueue.add(immutablePosition);
    }

    public boolean removeMatureCropWork(BlockPos position) {
        Objects.requireNonNull(position, "position");
        releaseMatureCropPositionClaim(position);
        boolean changed = matureCropWorkQueue.remove(position);
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(position));
        if (cell != null && cell.removeMatureCropWork(position)) {
            changed = true;
            cell.clearWorkStateIfEmpty();
            if (cell.isEmpty()) {
                workCells.remove(cell.getKey(), cell);
            }
        }
        return changed;
    }

    /**
     * Validates one mature-crop index entry against the live server state.
     * The queue is only a fast work index; this method is the authoritative
     * gate immediately before a future crop-work consumer acts on an entry.
     */
    public boolean validateMatureCropWork(ServerLevel level, BlockPos position) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(position, "position");
        if (!matureCropWorkQueue.contains(position)) {
            return removeMatureCropWork(position);
        }
        if (!containsPos(boundingBox, position)
                || !isChunkReady(level, position.getX() >> 4, position.getZ() >> 4)
                || !isMatureCropOnFarmland(level, position)) {
            return removeMatureCropWork(position);
        }
        workCells.computeIfAbsent(
                VillageWorkCell.Key.from(position), VillageWorkCell::new)
                .addMatureCropWork(position);
        return false;
    }

    /** Result of one bounded pass over mature-crop work-index entries. */
    public record MatureCropVerificationResult(boolean changed, int positionsChecked) {
    }

    /**
     * Revalidates a bounded number of mature-crop entries without loading
     * chunks. Entries in unloaded chunks are discarded because their cached
     * world state is no longer valid for work dispatch.
     */
    public MatureCropVerificationResult verifyMatureCropWork(ServerLevel level, int budget) {
        Objects.requireNonNull(level, "level");
        if (budget <= 0) {
            return new MatureCropVerificationResult(false, 0);
        }

        List<BlockPos> positions = new ArrayList<>();
        for (VillageWorkCell cell : workCells.values()) {
            positions.addAll(cell.getMatureCropWorkPositions());
        }
        int total = positions.size();
        if (total == 0) {
            matureCropVerificationCursor = 0;
            return new MatureCropVerificationResult(false, 0);
        }

        int start = Math.floorMod(matureCropVerificationCursor, total);
        int checks = Math.min(budget, total);
        boolean changed = false;
        for (int offset = 0; offset < checks; offset++) {
            changed |= validateMatureCropWork(level, positions.get((start + offset) % total));
        }
        matureCropVerificationCursor = (start + checks) % total;
        return new MatureCropVerificationResult(changed, checks);
    }

    private static boolean isMatureCropOnFarmland(ServerLevel level, BlockPos position) {
        BlockState cropState = level.getBlockState(position);
        return cropState.getBlock() instanceof CropBlock crop
                && crop.isMaxAge(cropState)
                && level.getBlockState(position.below()).getBlock() instanceof FarmBlock;
    }

    /** Returns an unmodifiable flattened view for presentation and diagnostics. */
    public Set<BlockPos> getMatureCropWorkQueue() {
        return Collections.unmodifiableSet(matureCropWorkQueue);
    }

    /** Returns mature-crop positions currently claimed by active farmer leases. */
    public Set<BlockPos> getClaimedMatureCropPositions() {
        return Collections.unmodifiableSet(claimedMatureCropPositions);
    }

    // Farmland registry methods

    /** Returns an unmodifiable view of the farmland registry. */
    public Set<BlockPos> getFarmlandRegistry() {
        return Collections.unmodifiableSet(farmlandRegistry);
    }

    /** Returns an unmodifiable view of canonical lower-half door positions. */
    public Set<BlockPos> getDoorRegistry() {
        return Collections.unmodifiableSet(doorRegistry);
    }

    /** Returns previously tracked door positions that are currently missing. */
    public Set<BlockPos> getMissingDoorRegistry() {
        return Collections.unmodifiableSet(missingDoorRegistry);
    }

    /** Returns the cached placement for an active or missing door, or {@code null} if unavailable. */
    @Nullable
    public DoorPlacement getDoorPlacement(BlockPos pos) {
        return doorPlacements.get(pos);
    }

    /** Returns an unmodifiable view of the repair queue. */
    public Set<BlockPos> getRepairQueue() {
        return Collections.unmodifiableSet(repairQueue);
    }

    /** Returns an unmodifiable view of claimed positions. */
    public Set<BlockPos> getClaimedPositions() {
        return Collections.unmodifiableSet(claimedPositions);
    }

    /** Returns an unmodifiable view of missing-door positions claimed by mayors. */
    public Set<BlockPos> getClaimedDoorPositions() {
        return Collections.unmodifiableSet(claimedDoorPositions);
    }

    /**
     * Reconciles the repair queue after a full scan. Positions still in the
     * farmland registry (already farmland again) are removed from the queue.
     * Positions with tillable blocks (dirt/grass) are kept and re-added to
     * the registry. All other positions are stale and removed.
     */
    private void reconcileRepairQueue(ServerLevel level) {
        Iterator<BlockPos> it = repairQueue.iterator();
        while (it.hasNext()) {
            BlockPos pos = it.next();
            if (farmlandRegistry.contains(pos)) {
                // Already farmland again: no longer needs repair
                it.remove();
            } else {
                BlockState state = level.getBlockState(pos);
                if (state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK)) {
                    // Tillable: keep in repair queue and track in registry
                    farmlandRegistry.add(pos.immutable());
                } else {
                    // Non-tillable (stone, air, etc.): truly stale
                    it.remove();
                }
            }
        }
        claimedPositions.retainAll(repairQueue);
        synchronizeRepairCells();
    }

    /** Adds a position to the farmland registry, returning whether persistent state changed. */
    public boolean addFarmland(BlockPos pos) {
        boolean added = farmlandRegistry.add(pos.immutable());
        if (fullScanState != null) fullScanState.farmland.add(pos.immutable());
        return added;
    }

    /** Adds a canonical door position and its placement, returning whether persistent state changed. */
    public boolean addDoor(BlockPos pos, BlockState state) {
        if (!doorRepairEnabled) {
            return false;
        }
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(state, "state");
        BlockPos immutablePos = pos.immutable();
        DoorPlacement placement = DoorPlacement.fromState(state);
        boolean changed = doorRegistry.add(immutablePos);
        changed |= missingDoorRegistry.remove(pos);
        changed |= claimedDoorPositions.remove(pos);
        changed |= !placement.equals(doorPlacements.put(immutablePos, placement));
        if (fullScanState != null) {
            fullScanState.doors.add(immutablePos);
            fullScanState.doorPlacements.put(immutablePos, placement);
        }
        if (changed) {
            EmeraldCapitalism.LOGGER.debug(
                    "[ECAP][DoorCache] ADD village={} base={} facing={} hinge={} doors={} missing={}",
                    villageId, pos, placement.facing(), placement.hinge(),
                    doorRegistry.size(), missingDoorRegistry.size());
        }
        return changed;
    }

    /** Removes a canonical door position from the registry. */
    public void removeDoor(BlockPos pos) {
        doorRegistry.remove(pos);
        if (!missingDoorRegistry.contains(pos)) {
            doorPlacements.remove(pos);
        }
        claimedDoorPositions.remove(pos);
        if (fullScanState != null) {
            fullScanState.doors.remove(pos);
            fullScanState.doorPlacements.remove(pos);
        }
    }

    /** Records a tracked door as missing after its block was destroyed. */
    public boolean markDoorMissing(BlockPos pos) {
        if (!doorRepairEnabled) {
            return false;
        }
        boolean wasTracked = doorRegistry.contains(pos);
        if (doorRegistry.remove(pos)) {
            missingDoorRegistry.add(pos.immutable());
        }
        if (fullScanState != null) {
            fullScanState.doors.remove(pos);
        }
        if (wasTracked) {
            EmeraldCapitalism.LOGGER.info(
                    "[ECAP][DoorCache] MISSING village={} base={} missingCount={} claimedBefore={}",
                    villageId, pos, missingDoorRegistry.size(), claimedDoorPositions.contains(pos));
        }
        return wasTracked;
    }

    /** Marks a missing door as repaired and removes its repair target. */
    public boolean markDoorRepaired(BlockPos pos) {
        if (!doorRepairEnabled) {
            return false;
        }
        boolean wasMissing = missingDoorRegistry.remove(pos);
        boolean wasAdded = doorRegistry.add(pos.immutable());
        claimedDoorPositions.remove(pos);
        if (fullScanState != null) {
            fullScanState.doors.add(pos.immutable());
        }
        EmeraldCapitalism.LOGGER.info(
                "[ECAP][DoorCache] REPAIRED village={} base={} wasMissing={} doors={} missing={}",
                villageId, pos, wasMissing, doorRegistry.size(), missingDoorRegistry.size());
        return wasMissing || wasAdded;
    }

    /** Clears remembered missing-door targets when a governor explicitly resets the door cache. */
    public boolean clearMissingDoors() {
        boolean changed = !missingDoorRegistry.isEmpty();
        doorPlacements.keySet().removeAll(missingDoorRegistry);
        missingDoorRegistry.clear();
        claimedDoorPositions.clear();
        return changed;
    }

    /** Removes a position from the farmland registry. */
    public void removeFarmland(BlockPos pos) {
        farmlandRegistry.remove(pos);
        if (fullScanState != null) fullScanState.farmland.remove(pos);
        removeFromRepairQueue(pos);
        removeMatureCropWork(pos.above());
        claimedPositions.remove(pos);
    }

    /** Adds a position to the repair queue if it is in the farmland registry. */
    public boolean addToRepairQueue(BlockPos pos) {
        return addToRepairQueue(pos, 0L);
    }

    /** Adds repair work and records when its cell became ready. */
    public boolean addToRepairQueue(BlockPos pos, long gameTime) {
        Objects.requireNonNull(pos, "pos");
        if (!farmlandRegistry.contains(pos) || !containsPos(boundingBox, pos)) {
            return false;
        }
        if (repairQueue.contains(pos)) {
            VillageWorkCell cell = workCells.computeIfAbsent(
                    VillageWorkCell.Key.from(pos), VillageWorkCell::new);
            cell.markWorkReady(gameTime);
            cell.addFarmlandRepair(pos);
            return false;
        }
        addRepairQueuePosition(pos);
        workCells.get(VillageWorkCell.Key.from(pos)).markWorkReady(gameTime);
        return true;
    }

    /** Removes a position from the repair queue. */
    public void removeFromRepairQueue(BlockPos pos) {
        Objects.requireNonNull(pos, "pos");
        releaseRepairPositionClaim(pos);
        repairQueue.remove(pos);
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(pos));
        if (cell != null) {
            cell.removeFarmlandRepair(pos);
            cell.clearWorkStateIfEmpty();
            if (cell.isEmpty()) {
                workCells.remove(cell.getKey(), cell);
            }
        }
    }

    /**
     * Claims a repair queue position for a farmer. Returns true if the position
     * was unclaimed and in the repair queue.
     */
    public boolean claimPosition(BlockPos pos) {
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(pos));
        // Retain this compatibility API for non-farmer repair callers, but do
        // not create an unowned claim on a cell already leased to a farmer.
        if (repairQueue.contains(pos) && !claimedPositions.contains(pos)
                && (cell == null || cell.getActiveLease() == null)) {
            claimedPositions.add(pos.immutable());
            return true;
        }
        return false;
    }

    /** Claims a queued repair position for the farmer's active work lease. */
    public boolean claimRepairPosition(UUID farmerId, BlockPos position) {
        return claimLeasePosition(farmerId, position, true);
    }

    /** Claims a queued mature crop position for the farmer's active work lease. */
    public boolean claimMatureCropPosition(UUID farmerId, BlockPos position) {
        return claimLeasePosition(farmerId, position, false);
    }

    /** Releases one repair claim owned by the farmer's active lease. */
    public boolean releaseRepairPositionClaim(UUID farmerId, BlockPos position) {
        return releaseLeasePositionClaim(farmerId, position, true);
    }

    /** Releases one mature-crop claim owned by the farmer's active lease. */
    public boolean releaseMatureCropPositionClaim(UUID farmerId, BlockPos position) {
        return releaseLeasePositionClaim(farmerId, position, false);
    }

    private boolean claimLeasePosition(UUID farmerId, BlockPos position, boolean repair) {
        Objects.requireNonNull(farmerId, "farmerId");
        Objects.requireNonNull(position, "position");
        if (repair ? !repairQueue.contains(position) : !matureCropWorkQueue.contains(position)) {
            return false;
        }

        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(position));
        VillageWorkCell.WorkLease lease = cell == null ? null : cell.getActiveLease();
        if (lease == null || !lease.farmerId().equals(farmerId)) {
            return false;
        }

        Set<BlockPos> claims = repair ? claimedPositions : claimedMatureCropPositions;
        if (claims.contains(position)) {
            return false;
        }
        if (!lease.claimPosition(position)) {
            return false;
        }
        claims.add(position.immutable());
        return true;
    }

    private boolean releaseLeasePositionClaim(UUID farmerId, BlockPos position, boolean repair) {
        Objects.requireNonNull(farmerId, "farmerId");
        Objects.requireNonNull(position, "position");
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(position));
        VillageWorkCell.WorkLease lease = cell == null ? null : cell.getActiveLease();
        if (lease == null || !lease.farmerId().equals(farmerId)) {
            return false;
        }
        boolean released = lease.releaseClaim(position);
        released |= (repair ? claimedPositions : claimedMatureCropPositions).remove(position);
        return released;
    }

    private boolean releaseLeaseAndClaims(VillageWorkCell cell, UUID farmerId) {
        VillageWorkCell.WorkLease lease = cell.getActiveLease();
        if (lease == null || !lease.farmerId().equals(farmerId)) {
            return false;
        }
        releaseClaimsForLease(cell, lease);
        return cell.releaseLease(farmerId);
    }

    private void releaseClaimsForLease(VillageWorkCell cell, VillageWorkCell.WorkLease lease) {
        for (BlockPos position : lease.claimedPositions()) {
            if (cell.getFarmlandRepairPositions().contains(position)) {
                claimedPositions.remove(position);
            }
            if (cell.getMatureCropWorkPositions().contains(position)) {
                claimedMatureCropPositions.remove(position);
            }
        }
    }

    private void releaseRepairPositionClaim(BlockPos position) {
        claimedPositions.remove(position);
        releasePositionFromActiveLeases(position, true);
    }

    private void releaseMatureCropPositionClaim(BlockPos position) {
        claimedMatureCropPositions.remove(position);
        releasePositionFromActiveLeases(position, false);
    }

    private void releasePositionFromActiveLeases(BlockPos position, boolean repair) {
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(position));
        if (cell == null || !cell.containsPosition(position)) {
            return;
        }
        VillageWorkCell.WorkLease lease = cell.getActiveLease();
        if (lease != null && (repair
                ? cell.getFarmlandRepairPositions().contains(position)
                : cell.getMatureCropWorkPositions().contains(position))) {
            lease.releaseClaim(position);
        }
    }

    /** Unclaims a position so another farmer can take it. */
    public void unclaimPosition(BlockPos pos) {
        releaseRepairPositionClaim(pos);
    }

    /** Clears all claimed positions. Called on server load. */
    public void clearClaimed() {
        claimedPositions.clear();
        claimedMatureCropPositions.clear();
        for (VillageWorkCell cell : workCells.values()) {
            VillageWorkCell.WorkLease lease = cell.getActiveLease();
            if (lease != null) {
                for (BlockPos position : new ArrayList<>(lease.claimedPositions())) {
                    if (cell.getFarmlandRepairPositions().contains(position)
                            || cell.getMatureCropWorkPositions().contains(position)) {
                        lease.releaseClaim(position);
                    }
                }
            }
        }
        claimedDoorPositions.clear();
    }

    /**
     * Returns the nearest unclaimed repair queue entry within the given range
     * of the specified position, or null if none found.
     */
    public BlockPos getNearestUnclaimedRepair(BlockPos origin, double maxRange) {
        return getNearestUnclaimedRepair(origin, maxRange, ignored -> true);
    }

    /** Returns the nearest unclaimed repair accepted by the supplied predicate. */
    @Nullable
    public BlockPos getNearestUnclaimedRepair(
            BlockPos origin, double maxRange, java.util.function.Predicate<BlockPos> acceptable) {
        return getNearestUnclaimedRepair(origin, maxRange, null, acceptable);
    }

    /** Returns the nearest acceptable repair restricted to one leased work cell. */
    @Nullable
    public BlockPos getNearestUnclaimedRepair(
            BlockPos origin, double maxRange, @Nullable VillageWorkCell.Key allowedCell,
            java.util.function.Predicate<BlockPos> acceptable) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(acceptable, "acceptable");
        double maxRangeSq = maxRange * maxRange;
        BlockPos nearest = null;
        double nearestDistSq = Double.MAX_VALUE;

        int minX = (int) Math.floor(origin.getX() - maxRange);
        int maxX = (int) Math.floor(origin.getX() + maxRange);
        int minZ = (int) Math.floor(origin.getZ() - maxRange);
        int maxZ = (int) Math.floor(origin.getZ() + maxRange);
        for (int chunkX = minX >> 4; chunkX <= maxX >> 4; chunkX++) {
            for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; chunkZ++) {
                VillageWorkCell.Key cellKey = new VillageWorkCell.Key(chunkX, chunkZ);
                if (allowedCell != null && !allowedCell.equals(cellKey)) {
                    continue;
                }
                VillageWorkCell cell = workCells.get(cellKey);
                if (cell == null) {
                    continue;
                }
                for (BlockPos pos : cell.getFarmlandRepairPositions()) {
                    if (!repairQueue.contains(pos)
                            || claimedPositions.contains(pos)
                            || !acceptable.test(pos)) {
                        continue;
                    }
                    double distSq = origin.distSqr(pos);
                    if (distSq <= maxRangeSq && distSq < nearestDistSq) {
                        nearestDistSq = distSq;
                        nearest = pos;
                    }
                }
            }
        }
        return nearest;
    }

    /** Returns the nearest acceptable queued crop in one leased work cell. */
    @Nullable
    public BlockPos getNearestUnclaimedMatureCrop(
            BlockPos origin, double maxRange, @Nullable VillageWorkCell.Key allowedCell,
            java.util.function.Predicate<BlockPos> acceptable) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(acceptable, "acceptable");
        double maxRangeSq = maxRange * maxRange;
        BlockPos nearest = null;
        double nearestDistSq = Double.MAX_VALUE;

        int minX = (int) Math.floor(origin.getX() - maxRange);
        int maxX = (int) Math.floor(origin.getX() + maxRange);
        int minZ = (int) Math.floor(origin.getZ() - maxRange);
        int maxZ = (int) Math.floor(origin.getZ() + maxRange);
        for (int chunkX = minX >> 4; chunkX <= maxX >> 4; chunkX++) {
            for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; chunkZ++) {
                VillageWorkCell.Key cellKey = new VillageWorkCell.Key(chunkX, chunkZ);
                if (allowedCell != null && !allowedCell.equals(cellKey)) {
                    continue;
                }
                VillageWorkCell cell = workCells.get(cellKey);
                if (cell == null) {
                    continue;
                }
                for (BlockPos pos : cell.getMatureCropWorkPositions()) {
                    if (!matureCropWorkQueue.contains(pos)
                            || claimedMatureCropPositions.contains(pos)
                            || !acceptable.test(pos)) {
                        continue;
                    }
                    double distSq = origin.distSqr(pos);
                    if (distSq <= maxRangeSq && distSq < nearestDistSq) {
                        nearestDistSq = distSq;
                        nearest = pos;
                    }
                }
            }
        }
        return nearest;
    }

    /** Returns the nearest unclaimed missing door within the given range, or null. */
    @Nullable
    public BlockPos getNearestUnclaimedMissingDoor(BlockPos origin, double maxRange) {
        return getNearestUnclaimedMissingDoor(origin, maxRange, ignored -> true);
    }

    /** Returns the nearest acceptable unclaimed missing door within the given range, or null. */
    @Nullable
    public BlockPos getNearestUnclaimedMissingDoor(
            BlockPos origin, double maxRange, java.util.function.Predicate<BlockPos> acceptable) {
        Objects.requireNonNull(acceptable, "acceptable");
        double maxRangeSq = maxRange * maxRange;
        BlockPos nearest = null;
        double nearestDistSq = Double.MAX_VALUE;
        for (BlockPos pos : missingDoorRegistry) {
            if (claimedDoorPositions.contains(pos) || !acceptable.test(pos)) {
                continue;
            }
            double distSq = origin.distSqr(pos);
            if (distSq <= maxRangeSq && distSq < nearestDistSq) {
                nearest = pos;
                nearestDistSq = distSq;
            }
        }
        return nearest;
    }

    /** Claims a missing door for one mayor until the repair goal finishes or stops. */
    public boolean claimDoorPosition(BlockPos pos, UUID mayorId) {
        Objects.requireNonNull(mayorId, "mayorId");
        if (missingDoorRegistry.contains(pos) && !claimedDoorPositions.contains(pos)) {
            BlockPos immutablePos = pos.immutable();
            claimedDoorPositions.add(immutablePos);
            doorClaimOwners.keySet().retainAll(claimedDoorPositions);
            doorClaimOwners.put(immutablePos, mayorId);
            return true;
        }
        return false;
    }

    /** Releases a missing door claim so another mayor can repair it. */
    public void unclaimDoorPosition(BlockPos pos) {
        claimedDoorPositions.remove(pos);
    }

    /** Releases only this village's door claims held by {@code mayorId}. */
    public boolean releaseDoorClaims(UUID mayorId) {
        Objects.requireNonNull(mayorId, "mayorId");
        return claimedDoorPositions.removeIf(pos -> mayorId.equals(doorClaimOwners.get(pos)));
    }

    // Data retrieval (from cache)

    /** Returns a copy of all cached bed head positions. */
    public List<BlockPos> getBedPositions() {
        return new ArrayList<>(cachedBedPositions);
    }

    /**
     * Replaces cached vanilla beds with this village's selected color. Emerald Green beds
     * are intentionally preserved. The cache must already be initialized; this method never
     * searches the bounding box for beds.
     */
    public int recolorCachedBeds(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        if (!cacheInitialized) {
            throw new IllegalStateException("Cannot recolor village beds before the bed cache is initialized");
        }

        Block replacement = villageColor.bedBlock();
        int replaced = 0;
        for (BlockPos headPos : List.copyOf(cachedBedPositions)) {
            BlockState headState = level.getBlockState(headPos);
            if (!isBedHead(headState) || headState.is(ECAPBlocks.EMERALD_GREEN_BED.get())) {
                continue;
            }

            BlockPos footPos = headPos.relative(BedBlock.getConnectedDirection(headState));
            BlockState footState = level.getBlockState(footPos);
            if (!isBedFoot(footState)
                    || footState.getBlock() != headState.getBlock()
                    || footState.getValue(BedBlock.FACING) != headState.getValue(BedBlock.FACING)) {
                continue;
            }
            if (headState.getBlock() == replacement && footState.getBlock() == replacement) {
                continue;
            }

            // BedBlock.updateShape removes a half whose partner is a different block, and the
            // resulting destroyBlock removes the partner too. UPDATE_KNOWN_SHAPE skips those
            // shape updates so the transient half-mismatched state cannot delete either half.
            int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
            level.setBlock(footPos, recoloredBedState(replacement, footState), flags);
            level.setBlock(headPos, recoloredBedState(replacement, headState), flags);
            replaced++;
        }

        recacheBedsFromCachedPositions(level);
        return replaced;
    }

    /**
     * Returns the current bed count as {@code [totalBeds, availableBeds]}
     * from the cache. The "available" count is based on BedBlock.OCCUPIED
     * state at the moment of the call.
     */
    public int[] countBeds(ServerLevel level) {
        if (!cacheInitialized) {
            return new int[]{0, 0};
        }
        int total = cachedBedPositions.size();
        int available = 0;
        for (BlockPos pos : cachedBedPositions) {
            BlockState state = level.getBlockState(pos);
            boolean occupied = state.hasProperty(BedBlock.OCCUPIED) && state.getValue(BedBlock.OCCUPIED);
            if (!occupied) {
                available++;
            }
        }
        return new int[]{total, available};
    }

    private static boolean isBedFoot(BlockState state) {
        return state.getBlock() instanceof BedBlock
                && state.hasProperty(BedBlock.PART)
                && state.getValue(BedBlock.PART) == BedPart.FOOT;
    }

    private static BlockState recoloredBedState(Block replacement, BlockState original) {
        return replacement.defaultBlockState()
                .setValue(BedBlock.FACING, original.getValue(BedBlock.FACING))
                .setValue(BedBlock.PART, original.getValue(BedBlock.PART))
                .setValue(BedBlock.OCCUPIED, original.getValue(BedBlock.OCCUPIED));
    }

    /** Rebuilds the cache from its existing positions without scanning the village volume. */
    private void recacheBedsFromCachedPositions(ServerLevel level) {
        Set<BlockPos> recached = new HashSet<>();
        for (BlockPos headPos : cachedBedPositions) {
            if (isBedHead(level.getBlockState(headPos))) {
                recached.add(headPos.immutable());
            }
        }
        cachedBedPositions.clear();
        cachedBedPositions.addAll(recached);
    }

    /**
     * Returns job-site entries from the cache, each marked as claimed or
     * unclaimed by cross-referencing members' {@code jobSitePos}.
     */
    public List<JobSiteEntry> getJobSites() {
        Set<BlockPos> claimedPositions = new HashSet<>();
        for (VillagerPOIRecord member : members.values()) {
            if (member.getJobSitePos() != null) {
                claimedPositions.add(member.getJobSitePos());
            }
        }

        List<JobSiteEntry> entries = new ArrayList<>();
        for (Map.Entry<BlockPos, String> entry : cachedJobSitePositions.entrySet()) {
            boolean claimed = claimedPositions.contains(entry.getKey());
            entries.add(new JobSiteEntry(entry.getKey(), entry.getValue(), claimed));
        }
        return entries;
    }

    // Dynamic bounding box

    /**
     * Adjusts the bounding box to fit all discovered village blocks (beds, job
     * sites, farmland, repair queues) and the bell position, plus
     * {@link #BOUNDARY_MARGIN} blocks on each side. The margin is allowed to
     * extend past the previous scan box so edge blocks retain tracking space.
     * If no blocks were found the box is left unchanged.
     */
    private void shrinkToFit() {
        // Collect all tracked positions
        List<BlockPos> allPositions = new ArrayList<>();
        allPositions.addAll(cachedBedPositions);
        allPositions.addAll(cachedJobSitePositions.keySet());
        allPositions.addAll(farmlandRegistry);
        allPositions.addAll(doorRegistry);
        allPositions.addAll(missingDoorRegistry);
        allPositions.addAll(repairQueue);
        allPositions.addAll(matureCropWorkQueue);

        if (allPositions.isEmpty()) {
            // Nothing found: keep current box (village might just have a bell)
            return;
        }

        // Start min/max from the bell so it is always included
        int minX = bellPosition.getX();
        int minY = bellPosition.getY();
        int minZ = bellPosition.getZ();
        int maxX = minX;
        int maxY = minY;
        int maxZ = minZ;

        for (BlockPos pos : allPositions) {
            minX = Math.min(minX, pos.getX());
            minY = Math.min(minY, pos.getY());
            minZ = Math.min(minZ, pos.getZ());
            maxX = Math.max(maxX, pos.getX());
            maxY = Math.max(maxY, pos.getY());
            maxZ = Math.max(maxZ, pos.getZ());
        }

        AABB tightBox = new AABB(
                minX - BOUNDARY_MARGIN, minY - BOUNDARY_MARGIN, minZ - BOUNDARY_MARGIN,
                maxX + BOUNDARY_MARGIN, maxY + BOUNDARY_MARGIN, maxZ + BOUNDARY_MARGIN
        );

        // Keep the complete margin even when a tracked block is on the old
        // boundary. The next scan must be able to observe newly placed blocks
        // in that extra space instead of pruning it back to the old box.
        AABB adjusted = tightBox;

        // Only update if the box actually changed meaningfully.
        if (adjusted.minX != boundingBox.minX || adjusted.minY != boundingBox.minY
                || adjusted.minZ != boundingBox.minZ || adjusted.maxX != boundingBox.maxX
                || adjusted.maxY != boundingBox.maxY || adjusted.maxZ != boundingBox.maxZ) {

            EmeraldCapitalism.LOGGER.info(
                    "[ECAP] Village {} bounding box adjusted from [({}, {}, {}) to ({}, {}, {})] "
                            + "to [({}, {}, {}) to ({}, {}, {})]",
                    villageId.toString().substring(0, 8),
                    (int) boundingBox.minX, (int) boundingBox.minY, (int) boundingBox.minZ,
                    (int) boundingBox.maxX, (int) boundingBox.maxY, (int) boundingBox.maxZ,
                    (int) adjusted.minX, (int) adjusted.minY, (int) adjusted.minZ,
                    (int) adjusted.maxX, (int) adjusted.maxY, (int) adjusted.maxZ
            );

            this.boundingBox = adjusted;
            pruneWorkCellsToBounds();
        }
    }

    // Internal scanning helpers

    /** Scans the given AABB for beds, job sites, farmland, and doors, adding to the caches. */
    private void scanArea(ServerLevel level, AABB area) {
        int minX = (int) Math.floor(area.minX);
        int minY = (int) Math.floor(area.minY);
        int minZ = (int) Math.floor(area.minZ);
        int maxX = (int) Math.floor(area.maxX);
        int maxY = (int) Math.floor(area.maxY);
        int maxZ = (int) Math.floor(area.maxZ);

        for (BlockPos pos : BlockPos.betweenClosed(minX, minY, minZ, maxX, maxY, maxZ)) {
            if (!isChunkReady(level, pos.getX() >> 4, pos.getZ() >> 4)) {
                continue;
            }
            BlockState state = level.getBlockState(pos);

            if (isBedHead(state)) {
                cachedBedPositions.add(pos.immutable());
            }

            String jobType = WORKSTATION_BLOCKS.get(state.getBlock().getClass());
            if (jobType != null) {
                cachedJobSitePositions.put(pos.immutable(), jobType);
            }

            if (state.getBlock() instanceof FarmBlock) {
                farmlandRegistry.add(pos.immutable());
            }
            if (doorRepairEnabled && isDoorBase(state)) {
                BlockPos immutablePos = pos.immutable();
                doorRegistry.add(immutablePos);
                doorPlacements.put(immutablePos, DoorPlacement.fromState(state));
            }
        }
    }

    /**
     * Scans only the volume that is in {@code newBox} but was not in
     * {@code oldBox}. This is the delta from a bounding-box expansion.
     */
    private void scanDeltaArea(ServerLevel level, AABB oldBox, AABB newBox) {
        // Scan the expanded box and skip positions inside the old box.
        // For most expansions (one side grows) this skips the vast majority of blocks.
        int minX = (int) Math.floor(newBox.minX);
        int minY = (int) Math.floor(newBox.minY);
        int minZ = (int) Math.floor(newBox.minZ);
        int maxX = (int) Math.floor(newBox.maxX);
        int maxY = (int) Math.floor(newBox.maxY);
        int maxZ = (int) Math.floor(newBox.maxZ);

        for (BlockPos pos : BlockPos.betweenClosed(minX, minY, minZ, maxX, maxY, maxZ)) {
            // Skip if this position was inside the old box (already cached)
            if (containsPos(oldBox, pos)) {
                continue;
            }
            if (!isChunkReady(level, pos.getX() >> 4, pos.getZ() >> 4)) {
                continue;
            }
            BlockState state = level.getBlockState(pos);

            if (isBedHead(state)) {
                cachedBedPositions.add(pos.immutable());
            }

            String jobType = WORKSTATION_BLOCKS.get(state.getBlock().getClass());
            if (jobType != null) {
                cachedJobSitePositions.put(pos.immutable(), jobType);
            }

            if (state.getBlock() instanceof FarmBlock) {
                farmlandRegistry.add(pos.immutable());
            }
            if (doorRepairEnabled && isDoorBase(state)) {
                BlockPos immutablePos = pos.immutable();
                doorRegistry.add(immutablePos);
                doorPlacements.put(immutablePos, DoorPlacement.fromState(state));
            }
        }
    }

    private static boolean containsPos(AABB box, BlockPos pos) {
        return pos.getX() >= box.minX && pos.getX() <= box.maxX
                && pos.getY() >= box.minY && pos.getY() <= box.maxY
                && pos.getZ() >= box.minZ && pos.getZ() <= box.maxZ;
    }

    // NBT Serialization

    public CompoundTag save(CompoundTag tag) {
        DataResult<net.minecraft.nbt.Tag> encoded = CODEC.encodeStart(NbtOps.INSTANCE, this);
        return encoded.resultOrPartial(message -> EmeraldCapitalism.LOGGER.error(
                        "[ECAP] Could not encode village record: {}", message))
                .filter(CompoundTag.class::isInstance)
                .map(CompoundTag.class::cast)
                .map(encodedTag -> {
                    tag.merge(encodedTag);
                    return tag;
                })
                .orElse(tag);
    }

    public static VillageRecord load(CompoundTag tag) {
        return CODEC.parse(NbtOps.INSTANCE, tag)
                .resultOrPartial(message -> EmeraldCapitalism.LOGGER.warn(
                        "[ECAP] Could not decode village record: {}", message))
                .orElseThrow(() -> new IllegalArgumentException("Invalid village record"));
    }
}

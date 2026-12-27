package com.orangevillager61.emeraldcapitalism.behavior;

import com.google.common.collect.ImmutableList;
import com.mojang.datafixers.util.Pair;
import com.orangevillager61.emeraldcapitalism.entity.ai.FarmerBreadBehavior;
import com.orangevillager61.emeraldcapitalism.entity.ai.FarmerWorkBehavior;
import com.orangevillager61.emeraldcapitalism.entity.ai.LumberjackWorkBehavior;
import com.orangevillager61.emeraldcapitalism.entity.ai.MayorDoorRepairBehavior;
import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerInventoryBankBehavior;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.behavior.RunOne;
import net.minecraft.world.entity.ai.behavior.OneShot;
import net.minecraft.world.entity.ai.behavior.WorkAtPoi;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.schedule.Activity;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Owns the mod's additions to the vanilla 1.21.1 villager goal packages.
 *
 * <p>NeoForge 21.1.219 has no public event for changing these static package
 * factories, so the version-sensitive mixin delegates here. Keeping package
 * composition outside the mixin preserves behavior order and priorities.</p>
 */
public final class VillagerGoalPackageIntegration {

    public static final int BEGGING_PRIORITY = 5;
    public static final int BOAT_AVOIDANCE_PRIORITY = 5;
    public static final int ZOMBIE_PLAGUE_AVOIDANCE_PRIORITY = 4;
    public static final int ZOMBIE_SMELL_PRIORITY = 1;
    public static final int HOSTILE_VILLAGE_PLAYER_FLEE_PRIORITY = 2;
    public static final int FENCE_GATE_PRIORITY = 6;
    /** Vanilla's WORK package runs its work-at-poi gate at this priority. */
    private static final int VANILLA_WORK_PRIORITY = 5;
    /** Vanilla's panic package puts both walk-away movers at this priority. */
    private static final int PANIC_MOVER_PRIORITY = 1;
    /** Vanilla's work package puts {@code SetWalkTargetFromBlockMemory(JOB_SITE)} at this priority. */
    private static final int VANILLA_JOB_SITE_WALKER_PRIORITY = 2;

    private VillagerGoalPackageIntegration() {
    }

    public static ImmutableList<Pair<Integer, ? extends BehaviorControl<? super Villager>>> addCoreBehaviors(
            List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> original) {
        List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> modified = new ArrayList<>(original);
        addIfMissing(modified, UseZombieSmellBehavior.class,
                ZOMBIE_SMELL_PRIORITY, UseZombieSmellBehavior::new);
        addIfMissing(modified, AvoidZombiePlagueBehavior.class,
                ZOMBIE_PLAGUE_AVOIDANCE_PRIORITY, AvoidZombiePlagueBehavior::new);
        addIfMissing(modified, FleeHostileVillagePlayerBehavior.class,
                HOSTILE_VILLAGE_PLAYER_FLEE_PRIORITY, FleeHostileVillagePlayerBehavior::new);
        addIfMissing(modified, InteractWithFenceGateBehavior.class, FENCE_GATE_PRIORITY,
                InteractWithFenceGateBehavior::new);
        addIfMissing(modified, AvoidBoatBehavior.class, BOAT_AVOIDANCE_PRIORITY, AvoidBoatBehavior::new);
        // In CORE for one instance per villager; the behavior gates itself on the activity.
        addIfMissing(modified, VillagerInventoryBankBehavior.class,
                VillagerInventoryBankBehavior.PRIORITY, VillagerInventoryBankBehavior::new);
        return ImmutableList.copyOf(modified);
    }

    public static ImmutableList<Pair<Integer, ? extends BehaviorControl<? super Villager>>> addIdleBehaviors(
            List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> original) {
        return withBegging(original, Activity.IDLE);
    }

    public static ImmutableList<Pair<Integer, ? extends BehaviorControl<? super Villager>>> addMeetBehaviors(
            List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> original) {
        return withBegging(original, Activity.MEET);
    }

    public static ImmutableList<Pair<Integer, ? extends BehaviorControl<? super Villager>>> addWorkBehaviors(
            List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> original) {
        return withBegging(original, Activity.WORK);
    }

    public static ImmutableList<Pair<Integer, ? extends BehaviorControl<? super Villager>>> addIdleBehaviors(
            VillagerProfession profession,
            List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> original) {
        return withEscort(profession, addIdleBehaviors(original), Activity.IDLE);
    }

    public static ImmutableList<Pair<Integer, ? extends BehaviorControl<? super Villager>>> addMeetBehaviors(
            VillagerProfession profession,
            List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> original) {
        return withEscort(profession, addMeetBehaviors(original), Activity.MEET);
    }

    /** Only a mayor escorts the governor candidate. */
    private static ImmutableList<Pair<Integer, ? extends BehaviorControl<? super Villager>>> withEscort(
            VillagerProfession profession,
            ImmutableList<Pair<Integer, ? extends BehaviorControl<? super Villager>>> original,
            Activity activity) {
        if (profession != ECAPVillagerProfessions.MAYOR.get()) {
            return original;
        }
        List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> modified = new ArrayList<>(original);
        addIfMissing(modified, MayorFollowCandidateBehavior.class, MayorFollowCandidateBehavior.PRIORITY,
                () -> new MayorFollowCandidateBehavior(activity));
        return ImmutableList.copyOf(modified);
    }

    /** Begging is never placed in REST, PANIC, RAID, or PLAY, so sleep and safety win there. */
    private static ImmutableList<Pair<Integer, ? extends BehaviorControl<? super Villager>>> withBegging(
            List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> original, Activity activity) {
        List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> modified = new ArrayList<>(original);
        addIfMissing(modified, BegForFoodBehavior.class, BEGGING_PRIORITY,
                () -> new BegForFoodBehavior(activity));
        return ImmutableList.copyOf(modified);
    }

    /**
     * Work package for {@code profession}. A banker's work side is held by
     * {@link BankerWorkSideBehavior}; vanilla's job-site {@code RunOne} (strolling, which
     * overwrites {@code WALK_TARGET} at any priority) is replaced by plain {@code WorkAtPoi},
     * so the work-side behavior and vanilla never alternate the walk target.
     */
    public static ImmutableList<Pair<Integer, ? extends BehaviorControl<? super Villager>>> addWorkBehaviors(
            VillagerProfession profession,
            List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> original) {
        ImmutableList<Pair<Integer, ? extends BehaviorControl<? super Villager>>> common =
                addWorkBehaviors(original);
        boolean banker = profession == ECAPVillagerProfessions.BANKER.get();
        boolean lumberjack = profession == ECAPVillagerProfessions.LUMBERJACK.get();
        if (profession == VillagerProfession.FARMER) {
            // Vanilla's farming (HarvestFarmland, UseBonemeal) stays in the job-site gate and the
            // job-site walker stays, so the farmer keeps its local work; the village work behavior
            // runs ahead of both and yields while the farmer is working at its job site.
            List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> farmer = new ArrayList<>(common);
            addIfMissing(farmer, FarmerWorkBehavior.class,
                    FarmerWorkBehavior.PRIORITY, FarmerWorkBehavior::new);
            addIfMissing(farmer, FarmerBreadBehavior.class,
                    FarmerBreadBehavior.PRIORITY, FarmerBreadBehavior::new);
            return ImmutableList.copyOf(farmer);
        }
        if (profession == ECAPVillagerProfessions.MAYOR.get()) {
            // Door repair adds to vanilla's work, so the job-site gate and walker stay; the
            // behavior republishes its target every tick while it runs.
            List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> mayor =
                    new ArrayList<>(withEscort(profession, common, Activity.WORK));
            addIfMissing(mayor, MayorDoorRepairBehavior.class,
                    MayorDoorRepairBehavior.PRIORITY, MayorDoorRepairBehavior::new);
            return ImmutableList.copyOf(mayor);
        }
        if (!banker && !lumberjack) {
            return common;
        }
        List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> modified = new ArrayList<>(common);
        removeJobSiteGate(modified);
        addIfMissing(modified, WorkAtPoi.class, VANILLA_WORK_PRIORITY, WorkAtPoi::new);
        if (banker) {
            addIfMissing(modified, BankerWorkSideBehavior.class,
                    BankerWorkSideBehavior.PRIORITY, BankerWorkSideBehavior::new);
        } else {
            // The lumberjack works away from its job site, so vanilla's pull back to the job
            // site goes too: this behavior walks back itself when it has nothing else to do.
            // Vanilla builds that behavior as an anonymous OneShot, so it is identified by its place
            // in the package: the only priority-2 OneShot ahead of this composition's own entries.
            modified.removeIf(entry -> entry.getFirst() == VANILLA_JOB_SITE_WALKER_PRIORITY
                    && entry.getSecond() instanceof OneShot);
            addIfMissing(modified, LumberjackWorkBehavior.class,
                    LumberjackWorkBehavior.PRIORITY, LumberjackWorkBehavior::new);
        }
        return ImmutableList.copyOf(modified);
    }

    /**
     * Vanilla's work package holds two {@code RunOne} gates: the minimal look-around gate first,
     * then the job-site gate (work, strolling, farming). Only the second is removed. Any other
     * shape, including a package already stripped, is left alone and caught by the tracked
     * package-contents test.
     */
    private static void removeJobSiteGate(
            List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> behaviors) {
        int gates = 0;
        for (int index = 0; index < behaviors.size(); index++) {
            if (behaviors.get(index).getSecond() instanceof RunOne && ++gates == 2) {
                behaviors.remove(index);
                return;
            }
        }
    }

    /**
     * Panic package with its two walk-away movers (from the nearest hostile, from the attacker)
     * wrapped in {@link CoverSeekingFlee}. Both sit at priority 1 in vanilla's order; wrapping is
     * idempotent and leaves every other entry, and the order, as vanilla has them.
     */
    @SuppressWarnings("unchecked")
    public static ImmutableList<Pair<Integer, ? extends BehaviorControl<? super Villager>>> addPanicBehaviors(
            List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> original) {
        List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> modified = new ArrayList<>(original);
        int movers = 0;
        for (int index = 0; index < modified.size() && movers < 2; index++) {
            Pair<Integer, ? extends BehaviorControl<? super Villager>> entry = modified.get(index);
            if (entry.getFirst() != PANIC_MOVER_PRIORITY) {
                continue;
            }
            if (!(entry.getSecond() instanceof CoverSeekingFlee)) {
                MemoryModuleType<? extends LivingEntity> threat = movers == 0
                        ? MemoryModuleType.NEAREST_HOSTILE : MemoryModuleType.HURT_BY_ENTITY;
                modified.set(index, Pair.of(PANIC_MOVER_PRIORITY,
                        new CoverSeekingFlee(threat, (BehaviorControl<Villager>) entry.getSecond())));
            }
            movers++;
        }
        return ImmutableList.copyOf(modified);
    }

    private static void addIfMissing(
            List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> behaviors,
            Class<? extends BehaviorControl<?>> behaviorType,
            int priority,
            Supplier<? extends BehaviorControl<? super Villager>> factory) {
        boolean alreadyPresent = behaviors.stream()
                .anyMatch(entry -> entry.getSecond().getClass() == behaviorType);
        if (!alreadyPresent) {
            behaviors.add(Pair.of(priority, factory.get()));
        }
    }
}

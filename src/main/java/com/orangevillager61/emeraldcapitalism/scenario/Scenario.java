package com.orangevillager61.emeraldcapitalism.scenario;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * One development scene that {@link ScenarioRunner} loads, starts, observes, and removes.
 *
 * <p>A scene builds its setup with the actors held with NoAI. After {@link #release()} it changes
 * the world only through the named external events of {@link #action}. It never ticks a behavior,
 * writes a Brain memory, sets a path, claims a POI, releases a claim, or moves a villager.
 * {@link #observe()}, {@link #result()}, and {@link #inspect} only read.
 */
public interface Scenario {

    enum Status { NOT_RUN, WAITING, PASS, FAIL }

    String id();

    /** The actions {@link #action} accepts. */
    List<String> actions();

    ServerLevel level();

    /** Hands every actor to its own Brain. */
    void release();

    boolean released();

    /**
     * Performs one named external event. {@code player} is needed only by actions that a player
     * would perform.
     *
     * @return a message for the caller, or null if the action is unknown
     */
    @Nullable
    String action(String id, @Nullable Player player);

    /** An external event waiting for its moment; the runner calls it every tick. */
    default void everyTick() {
    }

    /** Samples the scene once; the runner calls it every 20 ticks. */
    void observe();

    /** The status of the checkpoint {@code result} lists under {@code checkpoint}. */
    Status status(String checkpoint);

    List<String> result();

    /** One line per actor, or only for {@code target} when it is an actor. */
    List<String> inspect(@Nullable UUID target);

    /** Removes everything the scene added above its floor, and its village. */
    void reset();
}

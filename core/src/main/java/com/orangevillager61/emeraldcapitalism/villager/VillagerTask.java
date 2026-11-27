package com.orangevillager61.emeraldcapitalism.villager;

/**
 * What a villager is doing, as shown to players. The ordinal is the network value, and among the
 * tasks that running AI work reports, an earlier constant wins over a later one.
 */
public enum VillagerTask {
    UNKNOWN,

    FLEEING_PLAGUE,
    FLEEING_HOSTILE_PLAYER,
    AVOIDING_BOAT,
    ASKING_FOR_FOOD,
    VISITING_BANK,
    BUILDING_GOLEM,
    BUILDING_SKIRMISHER,
    FETCHING_DOOR_SUPPLIES,
    REPAIRING_DOOR,
    FOLLOWING_CANDIDATE,
    HARVESTING_CROPS,
    HARVESTING_PUMPKINS,
    REPAIRING_FARMLAND,
    TENDING_ORE_PROCESSOR,
    WALKING_TO_TREE,
    CHOPPING_TREE,
    INVENTORY_FULL,
    LOADING_FURNACE,
    COLLECTING_CHARCOAL,
    RETURNING_TO_WORK,
    WALKING_TO_BANK_COUNTER,
    TENDING_BANK,

    SLEEPING,
    TRADING,
    FLEEING_DANGER,
    HIDING_FROM_RAID,
    PREPARING_FOR_RAID,
    REACTING_TO_RAID,
    STARTING_FAMILY,
    EATING,
    GOING_TO_BED,
    RESTING,
    SOCIALIZING,
    PLAYING,
    WORKING,
    WANDERING,
    IDLE;

    private static final VillagerTask[] VALUES = values();

    /** Decodes a synced value; anything out of range is {@link #UNKNOWN}. */
    public static VillagerTask byNetworkId(int id) {
        return id >= 0 && id < VALUES.length ? VALUES[id] : UNKNOWN;
    }

    public int networkId() {
        return ordinal();
    }
}

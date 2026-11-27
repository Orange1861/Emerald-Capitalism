package com.orangevillager61.emeraldcapitalism.client.presentation;

import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;

/** Text and emphasis for the villager screen's current-task row. */
public final class VillagerTaskPresentation {

    private VillagerTaskPresentation() {
    }

    public record Row(String text, PresentationStyle style) {
    }

    public static Row row(VillagerTask task) {
        return new Row(text(task), style(task));
    }

    private static String text(VillagerTask task) {
        return switch (task) {
            case UNKNOWN -> "Unknown";
            case FLEEING_PLAGUE -> "Fleeing the plague";
            case FLEEING_HOSTILE_PLAYER -> "Fleeing a hostile player";
            case AVOIDING_BOAT -> "Avoiding a boat";
            case ASKING_FOR_FOOD -> "Asking for food";
            case VISITING_BANK -> "Visiting the bank";
            case BUILDING_GOLEM -> "Building a golem";
            case BUILDING_SKIRMISHER -> "Building a skirmisher";
            case FETCHING_DOOR_SUPPLIES -> "Fetching door supplies";
            case REPAIRING_DOOR -> "Repairing a door";
            case FOLLOWING_CANDIDATE -> "Following a candidate";
            case HARVESTING_CROPS -> "Harvesting crops";
            case HARVESTING_PUMPKINS -> "Harvesting pumpkins";
            case REPAIRING_FARMLAND -> "Repairing farmland";
            case TENDING_ORE_PROCESSOR -> "Tending the processor";
            case WALKING_TO_TREE -> "Walking to a tree";
            case CHOPPING_TREE -> "Chopping a tree";
            case INVENTORY_FULL -> "Inventory full";
            case LOADING_FURNACE -> "Loading a furnace";
            case COLLECTING_CHARCOAL -> "Collecting charcoal";
            case RETURNING_TO_WORK -> "Returning to work";
            case WALKING_TO_BANK_COUNTER -> "Going to the counter";
            case TENDING_BANK -> "Tending the bank";
            case SLEEPING -> "Sleeping";
            case TRADING -> "Trading";
            case FLEEING_DANGER -> "Fleeing danger";
            case HIDING_FROM_RAID -> "Hiding from a raid";
            case PREPARING_FOR_RAID -> "Preparing for a raid";
            case REACTING_TO_RAID -> "Caught up in a raid";
            case STARTING_FAMILY -> "Starting a family";
            case EATING -> "Eating";
            case GOING_TO_BED -> "Heading to bed";
            case RESTING -> "Resting";
            case SOCIALIZING -> "Socializing";
            case PLAYING -> "Playing";
            case WORKING -> "Working";
            case WANDERING -> "Wandering";
            case IDLE -> "Idle";
        };
    }

    private static PresentationStyle style(VillagerTask task) {
        return switch (task) {
            case FLEEING_PLAGUE, FLEEING_HOSTILE_PLAYER, FLEEING_DANGER, HIDING_FROM_RAID ->
                    PresentationStyle.NEGATIVE;
            case ASKING_FOR_FOOD, INVENTORY_FULL, PREPARING_FOR_RAID, REACTING_TO_RAID ->
                    PresentationStyle.WARNING;
            default -> PresentationStyle.NEUTRAL;
        };
    }
}

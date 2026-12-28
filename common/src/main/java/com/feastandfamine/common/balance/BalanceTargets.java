package com.feastandfamine.common.balance;

import com.feastandfamine.common.config.Timing;
import com.feastandfamine.common.state.WorldState;

import java.util.Map;

/**
 * What the owner wants the world to feel like ({@code balancing.yaml} with {@code states:}).
 *
 * @param states          every state's target
 * @param balanceToPlenty share of Balance's changes that go to Plenty
 * @param blightsPerDay   Blights per 24 hours of active time
 * @param worsenWeight    makes some famine stages likelier to worsen than others (1 = the same)
 * @param tierTime        how the time in Balance and Plenty divides between their three tiers
 */
public record BalanceTargets(Map<WorldState, StateTarget> states, double balanceToPlenty, double blightsPerDay,
                             Map<WorldState, Double> worsenWeight, double[] tierTime) {

    /**
     * @param averageSeconds mean length of a visit, the warning before its end included
     * @param evaluation     time between evaluations
     * @param memory         how many times likelier change is late in a visit than at its start
     */
    public record StateTarget(double averageSeconds, Timing evaluation, double memory) {}
}

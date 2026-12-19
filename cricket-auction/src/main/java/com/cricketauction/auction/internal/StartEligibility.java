package com.cricketauction.auction.internal;

import com.cricketauction.auction.TeamCountProvider.OwnerStatusCounts;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure start-eligibility rules shared by {@code startReadiness} / {@code actionItems} (FEAT-017 BR-10, BR-11)
 * and the Start check (FEAT-008 BR-4, {@link #violations}). T = registered teams, P = players not SOLD,
 * m / M = min / max players per team, r = retained players (FEAT-027 BR-8: R drops by r, ADR-0027).
 * No I/O: callers pass the counts in.
 */
final class StartEligibility {

    static final int REQUIRED_TEAMS = 2;

    private StartEligibility() {
    }

    /** R = (T − 1) × M + m; with fewer than 2 teams the 2-team value M + m (E1-Q25). */
    static int minPlayersToStart(int teams, int minPlayersPerTeam, int maxPlayersPerTeam) {
        int effectiveTeams = Math.max(teams, REQUIRED_TEAMS);
        return (effectiveTeams - 1) * maxPlayersPerTeam + minPlayersPerTeam;
    }

    static StartReadiness readiness(
            int players, int minPlayersPerTeam, int maxPlayersPerTeam, OwnerStatusCounts owners) {
        return readiness(players, 0, minPlayersPerTeam, maxPlayersPerTeam, owners);
    }

    /** As {@link #readiness(int, int, int, OwnerStatusCounts)} with {@code retained} players already in squads. */
    static StartReadiness readiness(
            int players, int retained, int minPlayersPerTeam, int maxPlayersPerTeam, OwnerStatusCounts owners) {
        int teams = owners.accepted() + owners.pending() + owners.rejected();
        int required = Math.max(0, minPlayersToStart(teams, minPlayersPerTeam, maxPlayersPerTeam) - retained);
        boolean eligible = teams >= REQUIRED_TEAMS
                && players >= required
                && owners.pending() == 0
                && owners.rejected() == 0;
        return new StartReadiness(
                teams, players, required, owners.accepted(), owners.pending(), owners.rejected(), eligible, retained);
    }

    /**
     * The suggestion when T ≥ 2 and P &lt; R (FEAT-008 BR-4); with retained players, pass P + r as {@code players}
     * (the same as P against R − r): at most one of Y, Z, W, tried in this order:
     * Y = P − (T − 1) × M if Y ≥ 1; else Z = ⌊(P − m) / (T − 1)⌋ if Z ≥ m; else W = ⌊P / T⌋ if W ≥ 1; else none.
     */
    static Suggestion suggestion(int teams, int players, int minPlayersPerTeam, int maxPlayersPerTeam) {
        if (teams < REQUIRED_TEAMS
                || players >= minPlayersToStart(teams, minPlayersPerTeam, maxPlayersPerTeam)) {
            return Suggestion.NONE;
        }
        int y = players - (teams - 1) * maxPlayersPerTeam;
        if (y >= 1) {
            return new Suggestion(y, null, null);
        }
        int z = Math.floorDiv(players - minPlayersPerTeam, teams - 1);
        if (z >= minPlayersPerTeam) {
            return new Suggestion(null, z, null);
        }
        int w = Math.floorDiv(players, teams);
        if (w >= 1) {
            return new Suggestion(null, null, w);
        }
        return Suggestion.NONE;
    }

    /**
     * The Start violations (FEAT-008 BR-4) in the order NOT_ENOUGH_TEAMS, TEAM_OWNERS_NOT_ACCEPTED,
     * NOT_ENOUGH_PLAYERS (Q42); empty when the auction can start. The player rule is not evaluated with
     * fewer than 2 teams.
     */
    static List<StartViolation> violations(StartReadiness readiness, int minPlayersPerTeam, int maxPlayersPerTeam) {
        List<StartViolation> violations = new ArrayList<>(3);
        int teams = readiness.teams();
        if (teams < REQUIRED_TEAMS) {
            violations.add(new StartViolation.NotEnoughTeams(teams, REQUIRED_TEAMS, REQUIRED_TEAMS - teams));
        }
        if (readiness.ownersPending() + readiness.ownersRejected() > 0) {
            violations.add(new StartViolation.TeamOwnersNotAccepted(
                    readiness.ownersPending(), readiness.ownersRejected()));
        }
        if (teams >= REQUIRED_TEAMS && readiness.players() < readiness.minPlayersToStart()) {
            Suggestion suggestion = suggestion(
                    teams, readiness.players() + readiness.retainedPlayers(), minPlayersPerTeam, maxPlayersPerTeam);
            violations.add(new StartViolation.NotEnoughPlayers(
                    teams,
                    readiness.players(),
                    readiness.minPlayersToStart(),
                    readiness.minPlayersToStart() - readiness.players(),
                    suggestion.minPlayersPerTeam(),
                    suggestion.maxPlayersPerTeam(),
                    suggestion.minAndMaxPlayersPerTeam()));
        }
        return List.copyOf(violations);
    }

    /** The auctioneer's action items in BR-11 order; empty when the auction is ready to start. */
    static List<ActionItem> actionItems(StartReadiness readiness, int minPlayersPerTeam, int maxPlayersPerTeam) {
        List<ActionItem> items = new ArrayList<>(4);
        int teams = readiness.teams();
        if (teams < REQUIRED_TEAMS) {
            int toAdd = REQUIRED_TEAMS - teams;
            items.add(new ActionItem(ActionItem.Code.ADD_TEAMS, toAdd, "Add " + toAdd + " more team(s)"));
        }
        if (readiness.ownersPending() > 0) {
            int pending = readiness.ownersPending();
            items.add(new ActionItem(ActionItem.Code.OWNERS_PENDING, pending,
                    pending + " team owner(s) haven't accepted yet"));
        }
        if (readiness.ownersRejected() > 0) {
            int rejected = readiness.ownersRejected();
            items.add(new ActionItem(ActionItem.Code.OWNERS_REJECTED, rejected,
                    rejected + " team owner(s) declined: change the owner or remove the team"));
        }
        if (teams >= REQUIRED_TEAMS && readiness.players() < readiness.minPlayersToStart()) {
            int toAdd = readiness.minPlayersToStart() - readiness.players();
            Suggestion suggestion = suggestion(
                    teams, readiness.players() + readiness.retainedPlayers(), minPlayersPerTeam, maxPlayersPerTeam);
            items.add(new ActionItem(ActionItem.Code.ADD_PLAYERS, toAdd,
                    "Add " + toAdd + " more players" + suggestion.text()));
        }
        return List.copyOf(items);
    }

    /** At most one of the three values is set (FEAT-008 BR-4). */
    record Suggestion(Integer minPlayersPerTeam, Integer maxPlayersPerTeam, Integer minAndMaxPlayersPerTeam) {

        static final Suggestion NONE = new Suggestion(null, null, null);

        /** The suffix shared by the FEAT-008 Start detail and the ADD_PLAYERS message (Q40). */
        String text() {
            if (minPlayersPerTeam != null) {
                return " or reduce min players per team to " + minPlayersPerTeam;
            }
            if (maxPlayersPerTeam != null) {
                return " or reduce max players per team to " + maxPlayersPerTeam;
            }
            if (minAndMaxPlayersPerTeam != null) {
                return " or set min and max players per team to " + minAndMaxPlayersPerTeam;
            }
            return "";
        }
    }
}

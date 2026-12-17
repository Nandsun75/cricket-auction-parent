package com.cricketauction.auction.internal;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * One entry of {@code violations[]} on 409 {@code START_PRECONDITIONS_NOT_MET} (FEAT-008 BR-4, BR-5). The
 * {@code detail} is not serialized: the problem {@code detail} is the first violation's (Q42).
 */
sealed interface StartViolation
        permits StartViolation.NotEnoughTeams, StartViolation.TeamOwnersNotAccepted, StartViolation.NotEnoughPlayers {

    @JsonProperty("code")
    String code();

    @JsonIgnore
    String detail();

    /** T &lt; 2: {@code teamsToAdd = 2 − T}. */
    @JsonPropertyOrder({"code", "teams", "requiredTeams", "teamsToAdd"})
    record NotEnoughTeams(int teams, int requiredTeams, int teamsToAdd) implements StartViolation {

        @Override
        public String code() {
            return "NOT_ENOUGH_TEAMS";
        }

        @Override
        public String detail() {
            return "Auction can't be started: add " + teamsToAdd + " more team(s), at least "
                    + requiredTeams + " teams are required";
        }
    }

    /** Owners who have not accepted: pending + rejected (rev6, E1-Q68). */
    @JsonPropertyOrder({"code", "pending", "rejected"})
    record TeamOwnersNotAccepted(int pending, int rejected) implements StartViolation {

        @Override
        public String code() {
            return "TEAM_OWNERS_NOT_ACCEPTED";
        }

        @Override
        public String detail() {
            return "Auction can't be started: " + (pending + rejected) + " team owner(s) have not accepted";
        }
    }

    /** T ≥ 2 and P &lt; R; at most one suggestion is set, the others are {@code null} in the JSON. */
    @JsonPropertyOrder({"code", "teams", "players", "requiredPlayers", "playersToAdd",
            "suggestedMinPlayersPerTeam", "suggestedMaxPlayersPerTeam", "suggestedMinAndMaxPlayersPerTeam"})
    @JsonInclude(JsonInclude.Include.ALWAYS)
    record NotEnoughPlayers(
            int teams,
            int players,
            int requiredPlayers,
            int playersToAdd,
            Integer suggestedMinPlayersPerTeam,
            Integer suggestedMaxPlayersPerTeam,
            Integer suggestedMinAndMaxPlayersPerTeam) implements StartViolation {

        @Override
        public String code() {
            return "NOT_ENOUGH_PLAYERS";
        }

        @Override
        public String detail() {
            StartEligibility.Suggestion suggestion = new StartEligibility.Suggestion(
                    suggestedMinPlayersPerTeam, suggestedMaxPlayersPerTeam, suggestedMinAndMaxPlayersPerTeam);
            return "Auction can't be started with available players: add " + playersToAdd + " players"
                    + suggestion.text();
        }
    }
}

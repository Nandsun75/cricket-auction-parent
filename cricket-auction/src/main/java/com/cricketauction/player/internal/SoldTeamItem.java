package com.cricketauction.player.internal;

import com.cricketauction.team.TeamSummary;

/** Team summary embedded in auction results without leaking team internals (FEAT-015 BR-5). */
record SoldTeamItem(long id, String name, String logoUrl) {

    static SoldTeamItem from(TeamSummary team) {
        return new SoldTeamItem(team.id(), team.name(), team.logoUrl());
    }
}

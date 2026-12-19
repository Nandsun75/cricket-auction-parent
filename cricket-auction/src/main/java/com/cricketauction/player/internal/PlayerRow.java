package com.cricketauction.player.internal;

import com.cricketauction.player.Captaincy;
import com.cricketauction.player.PlayerLot;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import java.time.Instant;

/** Database projection of {@code player_player}. */
record PlayerRow(
        long id,
        long auctionId,
        String firstName,
        String lastName,
        PlayerRole role,
        String phone,
        Long basePrice,
        PlayerStatus status,
        String photoKey,
        String photoContentType,
        Long soldPrice,
        Long soldTeamId,
        Instant soldAt,
        long version,
        Instant createdAt,
        Instant updatedAt,
        boolean retained,
        Captaincy captaincy) {

    /** A row that is not retained (as before FEAT-027). */
    PlayerRow(
            long id,
            long auctionId,
            String firstName,
            String lastName,
            PlayerRole role,
            String phone,
            Long basePrice,
            PlayerStatus status,
            String photoKey,
            String photoContentType,
            Long soldPrice,
            Long soldTeamId,
            Instant soldAt,
            long version,
            Instant createdAt,
            Instant updatedAt) {
        this(id, auctionId, firstName, lastName, role, phone, basePrice, status, photoKey, photoContentType,
                soldPrice, soldTeamId, soldAt, version, createdAt, updatedAt, false, null);
    }

    String photoUrl(String auctionPublicId) {
        return photoKey == null
                ? null
                : "/api/v1/auctions/" + auctionPublicId + "/players/" + id + "/photo";
    }

    PlayerResponse toResponse(String auctionPublicId, boolean isOwner) {
        String photoUrl = photoUrl(auctionPublicId);
        boolean sold = status == PlayerStatus.SOLD;
        Long price = sold ? soldPrice : null;
        Long teamId = sold ? soldTeamId : null;
        Instant at = sold ? soldAt : null;
        if (isOwner) {
            return new PlayerResponse.Owner(id, auctionPublicId, firstName, lastName, role, phone,
                    basePrice, status, photoUrl, price, teamId, at, version, createdAt, updatedAt,
                    retained, Captaincy.shown(retained, captaincy));
        }
        return new PlayerResponse.Public(id, auctionPublicId, firstName, lastName, role,
                basePrice, status, photoUrl, price, teamId, at, version, createdAt, updatedAt,
                retained, Captaincy.shown(retained, captaincy));
    }

    PlayerLot toLot() {
        return new PlayerLot(id, auctionId, firstName, lastName, role, basePrice, status,
                photoKey != null, soldPrice, soldTeamId, soldAt, version, retained,
                Captaincy.shown(retained, captaincy));
    }
}

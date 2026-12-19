package com.cricketauction.auction.internal;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidRules;
import com.cricketauction.auction.BidSlab;
import com.cricketauction.common.web.ApiException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only {@link AuctionDirectory} backed by {@link AuctionRepository}. */
@Service
class DefaultAuctionDirectory implements AuctionDirectory {

    private final AuctionRepository repository;

    DefaultAuctionDirectory(AuctionRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public AuctionRef find(String publicId) {
        return repository.findByPublicId(publicId)
                .map(AuctionRow::toRef)
                .orElseThrow(DefaultAuctionDirectory::notFound);
    }

    @Override
    @Transactional(readOnly = true)
    public AuctionRef findById(long auctionId) {
        return repository.findById(auctionId)
                .map(AuctionRow::toRef)
                .orElseThrow(DefaultAuctionDirectory::notFound);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Long, AuctionStatus> findStatusesByIds(Collection<Long> ids) {
        return repository.findStatusesByIds(ids);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Long, String> findPublicIdsByIds(Collection<Long> ids) {
        return repository.findPublicIdsByIds(ids);
    }

    @Override
    @Transactional(readOnly = true)
    public BidRules bidRules(long auctionId) {
        AuctionRow row = repository.findById(auctionId)
                .orElseThrow(DefaultAuctionDirectory::notFound);
        List<BidSlab> slabs = repository.findSlabs(auctionId);
        return new BidRules(row.minBid(), row.bidIncrement(), row.minPlayersPerTeam(), row.maxPlayersPerTeam(), slabs);
    }

    @Override
    @Transactional(readOnly = true)
    public OptionalInt maxRetainedPerTeam(long auctionId) {
        Integer max = repository.findById(auctionId)
                .orElseThrow(DefaultAuctionDirectory::notFound)
                .maxRetainedPerTeam();
        return max == null || max == 0 ? OptionalInt.empty() : OptionalInt.of(max);
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "AUCTION_NOT_FOUND", "Auction not found.");
    }
}

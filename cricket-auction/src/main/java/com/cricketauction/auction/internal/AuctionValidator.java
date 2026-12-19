package com.cricketauction.auction.internal;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidSlab;
import com.cricketauction.auction.ParticipationRole;
import com.cricketauction.common.validation.RoundAmount;
import com.cricketauction.common.web.ApiException;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/**
 * Validates create, edit and list inputs for {@code /api/v1/auctions} (FEAT-002 BR-6..BR-9, BR-12, BR-13, BR-17).
 * All field rules are evaluated together with strict JSON types (no coercion). Cross-field rules run only
 * when every field they rely on is valid on its own.
 */
final class AuctionValidator {

    static final long MIN_BUDGET = 1_000L;
    static final long MAX_BUDGET = 1_000_000_000L;
    static final int MAX_PLAYERS_LIMIT = 30;
    static final int MAX_NAME_LENGTH = 100;
    static final int MAX_SLABS = 10;
    static final Duration MAX_START_AHEAD = Duration.ofDays(365);
    static final int DEFAULT_PAGE = 0;
    static final int DEFAULT_SIZE = 20;
    static final int MAX_PAGE_SIZE = 100;

    private static final BigInteger HUNDRED = BigInteger.valueOf(100L);
    private static final BigInteger SEVEN = BigInteger.valueOf(7L);

    record ValidAuction(
            String name,
            Instant scheduledStartAt,
            long budgetPerTeam,
            int minPlayersPerTeam,
            int maxPlayersPerTeam,
            long minBid,
            long bidIncrement,
            List<BidSlab> bidSlabs,
            Integer maxRetainedPerTeam) {

        /** Settings with retentions off ({@code maxRetainedPerTeam = null}). */
        ValidAuction(
                String name,
                Instant scheduledStartAt,
                long budgetPerTeam,
                int minPlayersPerTeam,
                int maxPlayersPerTeam,
                long minBid,
                long bidIncrement,
                List<BidSlab> bidSlabs) {
            this(name, scheduledStartAt, budgetPerTeam, minPlayersPerTeam, maxPlayersPerTeam, minBid, bidIncrement,
                    bidSlabs, null);
        }
    }

    record ValidUpdate(ValidAuction auction, long version) {
    }

    record ListQuery(Set<AuctionStatus> statuses, Set<ParticipationRole> roles, int page, int size) {
    }

    private record IndexedSlab(int originalIndex, long fromAmount, long increment) {
    }

    private AuctionValidator() {
    }

    static ValidAuction validateCreate(AuctionRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        ValidAuction valid = validateAuctionFields(
                request.name(),
                request.scheduledStartAt(),
                request.budgetPerTeam(),
                request.minPlayersPerTeam(),
                request.maxPlayersPerTeam(),
                request.minBid(),
                request.bidIncrement(),
                request.bidSlabs(),
                request.maxRetainedPerTeam(),
                errors);
        if (!errors.isEmpty()) {
            throw validationFailed(errors);
        }
        return valid;
    }

    static ValidUpdate validateUpdate(UpdateAuctionRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        ValidAuction valid = validateAuctionFields(
                request.name(),
                request.scheduledStartAt(),
                request.budgetPerTeam(),
                request.minPlayersPerTeam(),
                request.maxPlayersPerTeam(),
                request.minBid(),
                request.bidIncrement(),
                request.bidSlabs(),
                request.maxRetainedPerTeam(),
                errors);
        Long version = asJsonLong(request.version());
        if (version == null || version < 0) {
            errors.add(error("version", "must be an integer greater than or equal to 0"));
        }
        if (!errors.isEmpty()) {
            throw validationFailed(errors);
        }
        return new ValidUpdate(valid, version);
    }

    /** BR-7: runs only after all BR-6/BR-9 field rules pass. */
    static void validateStartTimeRange(Instant scheduledStartAt, Instant now) {
        if (!scheduledStartAt.isAfter(now)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "START_TIME_NOT_IN_FUTURE",
                    "Scheduled start time must be in the future.")
                    .withProperty("fieldErrors", List.of(error("scheduledStartAt", "must be in the future")));
        }
        if (scheduledStartAt.isAfter(now.plus(MAX_START_AHEAD))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "START_TIME_TOO_FAR",
                    "Scheduled start time must be at most 365 days in the future.")
                    .withProperty("fieldErrors",
                            List.of(error("scheduledStartAt", "must be at most 365 days in the future")));
        }
    }

    static ListQuery validateListQuery(String[] rawStatuses, String[] rawRoles, String rawPage, String rawSize) {
        List<Map<String, String>> errors = new ArrayList<>();

        Set<AuctionStatus> statuses = EnumSet.noneOf(AuctionStatus.class);
        if (rawStatuses != null) {
            boolean statusFailed = false;
            for (String raw : rawStatuses) {
                AuctionStatus parsed = parseStatus(raw);
                if (parsed == null) {
                    statusFailed = true;
                } else {
                    statuses.add(parsed);
                }
            }
            if (statusFailed) {
                errors.add(error("status", "must be one of DRAFT, LIVE, COMPLETED"));
            }
        }

        Set<ParticipationRole> roles = EnumSet.noneOf(ParticipationRole.class);
        if (rawRoles != null) {
            boolean roleFailed = false;
            for (String raw : rawRoles) {
                ParticipationRole parsed = parseRole(raw);
                if (parsed == null) {
                    roleFailed = true;
                } else {
                    roles.add(parsed);
                }
            }
            if (roleFailed) {
                errors.add(error("role", "must be one of AUCTIONEER, TEAM_OWNER, PLAYER"));
            }
        }

        int page = DEFAULT_PAGE;
        if (rawPage != null) {
            Integer parsed = parseNonNegativeInt(rawPage);
            if (parsed == null) {
                errors.add(error("page", "must be an integer greater than or equal to 0"));
            } else {
                page = parsed;
            }
        }

        int size = DEFAULT_SIZE;
        if (rawSize != null) {
            Integer parsed = parseNonNegativeInt(rawSize);
            if (parsed == null || parsed < 1 || parsed > MAX_PAGE_SIZE) {
                errors.add(error("size", "must be an integer between 1 and " + MAX_PAGE_SIZE));
            } else {
                size = parsed;
            }
        }

        if (!errors.isEmpty()) {
            throw validationFailed(errors);
        }
        return new ListQuery(statuses, roles, page, size);
    }

    private static ValidAuction validateAuctionFields(
            Object rawName,
            Object rawScheduledStartAt,
            Object rawBudget,
            Object rawMinPlayers,
            Object rawMaxPlayers,
            Object rawMinBid,
            Object rawBidIncrement,
            Object rawBidSlabs,
            Object rawMaxRetained,
            List<Map<String, String>> errors) {

        String name = rawName instanceof String s ? s.strip() : null;
        if (name == null || name.isEmpty() || name.codePointCount(0, name.length()) > MAX_NAME_LENGTH) {
            errors.add(error("name", "must be a non-blank string of 1 to 100 characters"));
        }

        Instant scheduledStartAt = parseIsoInstantWithOffset(rawScheduledStartAt);
        if (scheduledStartAt == null) {
            errors.add(error("scheduledStartAt", "must be an ISO-8601 date-time with Z or an offset"));
        }

        Long budget = asJsonLong(rawBudget);
        boolean budgetValid = budget != null && budget >= MIN_BUDGET && budget <= MAX_BUDGET;
        if (!budgetValid) {
            errors.add(error("budgetPerTeam", "must be an integer between 1,000 and 1,000,000,000"));
        }

        Long minPlayersLong = asJsonLong(rawMinPlayers);
        boolean minPlayersValid = minPlayersLong != null && minPlayersLong >= 1 && minPlayersLong <= Integer.MAX_VALUE;
        if (!minPlayersValid) {
            errors.add(error("minPlayersPerTeam", "must be an integer greater than or equal to 1"));
        }

        Long maxPlayersLong = asJsonLong(rawMaxPlayers);
        boolean maxPlayersStandaloneValid = maxPlayersLong != null
                && maxPlayersLong >= 1 && maxPlayersLong <= MAX_PLAYERS_LIMIT;
        if (!maxPlayersStandaloneValid) {
            errors.add(error("maxPlayersPerTeam", "must be an integer between 1 and " + MAX_PLAYERS_LIMIT));
        } else if (minPlayersValid && maxPlayersLong < minPlayersLong) {
            errors.add(error("maxPlayersPerTeam", "must be greater than or equal to minPlayersPerTeam"));
        }

        Long minBid = asJsonLong(rawMinBid);
        boolean minBidStandaloneValid = false;
        if (minBid == null || minBid < 1) {
            errors.add(error("minBid", "must be a positive integer"));
        } else if (!RoundAmount.isRound(minBid)) {
            errors.add(error("minBid", RoundAmount.MESSAGE));
        } else {
            minBidStandaloneValid = true;
        }
        boolean minBidValid = minBidStandaloneValid;
        if (minBidStandaloneValid && budgetValid && !withinSevenPercent(minBid, budget)) {
            errors.add(error("minBid", "must be at most 7% of budgetPerTeam"));
            minBidValid = false;
        }

        Long bidIncrement = asJsonLong(rawBidIncrement);
        boolean bidIncrementStandaloneValid = false;
        if (bidIncrement == null || bidIncrement < 1) {
            errors.add(error("bidIncrement", "must be a positive integer"));
        } else if (!RoundAmount.isRound(bidIncrement)) {
            errors.add(error("bidIncrement", RoundAmount.MESSAGE));
        } else {
            bidIncrementStandaloneValid = true;
        }
        boolean bidIncrementValid = bidIncrementStandaloneValid;
        if (bidIncrementStandaloneValid && budgetValid && bidIncrement > budget) {
            errors.add(error("bidIncrement", "must be at most budgetPerTeam"));
            bidIncrementValid = false;
        }

        if (budgetValid && minPlayersValid && minBidValid) {
            BigInteger requiredBudget = BigInteger.valueOf(minPlayersLong).multiply(BigInteger.valueOf(minBid));
            if (BigInteger.valueOf(budget).compareTo(requiredBudget) < 0) {
                errors.add(error("budgetPerTeam", "must be at least minPlayersPerTeam * minBid"));
            }
        }

        List<BidSlab> sortedSlabs = validateBidSlabs(
                rawBidSlabs,
                budgetValid ? budget : null,
                minBidValid ? minBid : null,
                bidIncrementValid ? bidIncrement : null,
                errors);

        Integer maxRetained = null;
        if (rawMaxRetained != null) {
            Long maxRetainedLong = asJsonLong(rawMaxRetained);
            if (maxRetainedLong == null || maxRetainedLong < 0 || maxRetainedLong > MAX_PLAYERS_LIMIT) {
                errors.add(error("maxRetainedPerTeam",
                        "must be null or an integer between 0 and " + MAX_PLAYERS_LIMIT));
            } else if (maxPlayersStandaloneValid && maxRetainedLong > maxPlayersLong) {
                errors.add(error("maxRetainedPerTeam", "must be less than or equal to maxPlayersPerTeam"));
            } else {
                maxRetained = maxRetainedLong.intValue();
            }
        }

        if (!errors.isEmpty()) {
            return null;
        }
        return new ValidAuction(
                name,
                scheduledStartAt,
                budget,
                minPlayersLong.intValue(),
                maxPlayersLong.intValue(),
                minBid,
                bidIncrement,
                sortedSlabs,
                maxRetained);
    }

    private static List<BidSlab> validateBidSlabs(
            Object rawBidSlabs,
            Long budget,
            Long minBid,
            Long bidIncrement,
            List<Map<String, String>> errors) {
        if (rawBidSlabs == null) {
            return List.of();
        }
        if (!(rawBidSlabs instanceof List<?> rawList)) {
            errors.add(error("bidSlabs", "must be an array of bid slabs"));
            return List.of();
        }
        if (rawList.size() > MAX_SLABS) {
            errors.add(error("bidSlabs", "must contain at most " + MAX_SLABS + " slabs"));
            return List.of();
        }
        if (rawList.isEmpty()) {
            return List.of();
        }

        List<IndexedSlab> validRows = new ArrayList<>();
        for (int i = 0; i < rawList.size(); i++) {
            Object item = rawList.get(i);
            String prefix = "bidSlabs[" + i + "]";
            if (!(item instanceof Map<?, ?> map)) {
                errors.add(error(prefix, "must be an object with fromAmount and increment"));
                continue;
            }
            Long fromAmount = asJsonLong(map.get("fromAmount"));
            boolean fromValid = true;
            if (fromAmount == null || fromAmount < 1) {
                errors.add(error(prefix + ".fromAmount", "must be a positive integer"));
                fromValid = false;
            } else if (!RoundAmount.isRound(fromAmount)) {
                errors.add(error(prefix + ".fromAmount", RoundAmount.MESSAGE));
                fromValid = false;
            } else {
                if (minBid != null && fromAmount <= minBid) {
                    errors.add(error(prefix + ".fromAmount", "must be greater than minBid"));
                    fromValid = false;
                } else if (budget != null && fromAmount >= budget) {
                    errors.add(error(prefix + ".fromAmount", "must be less than budgetPerTeam"));
                    fromValid = false;
                }
            }

            Long increment = asJsonLong(map.get("increment"));
            boolean incValid = true;
            if (increment == null || increment < 1) {
                errors.add(error(prefix + ".increment", "must be a positive integer"));
                incValid = false;
            } else if (!RoundAmount.isRound(increment)) {
                errors.add(error(prefix + ".increment", RoundAmount.MESSAGE));
                incValid = false;
            } else if (budget != null && increment > budget) {
                errors.add(error(prefix + ".increment", "must be at most budgetPerTeam"));
                incValid = false;
            }

            if (fromValid && incValid) {
                validRows.add(new IndexedSlab(i, fromAmount, increment));
            }
        }

        // Duplicate fromAmount: report the second (and any subsequent) occurrence as sent (D-12, AC-16a).
        Set<Long> seenFrom = new HashSet<>();
        List<IndexedSlab> uniqueRows = new ArrayList<>();
        for (IndexedSlab row : validRows) {
            if (!seenFrom.add(row.fromAmount())) {
                errors.add(error("bidSlabs[" + row.originalIndex() + "].fromAmount",
                        "duplicate fromAmount in bidSlabs"));
            } else {
                uniqueRows.add(row);
            }
        }

        // Growth check in fromAmount ascending order, reporting the offending slab's as-sent index (D-12, AC-16a).
        uniqueRows.sort(Comparator.comparingLong(IndexedSlab::fromAmount));
        if (!uniqueRows.isEmpty()) {
            IndexedSlab first = uniqueRows.get(0);
            if (bidIncrement != null && first.increment() <= bidIncrement) {
                errors.add(error("bidSlabs[" + first.originalIndex() + "].increment",
                        "must be larger than bidIncrement"));
            }
            for (int j = 1; j < uniqueRows.size(); j++) {
                IndexedSlab prev = uniqueRows.get(j - 1);
                IndexedSlab curr = uniqueRows.get(j);
                if (curr.increment() <= prev.increment()) {
                    errors.add(error("bidSlabs[" + curr.originalIndex() + "].increment",
                            "must be larger than the increment of the slab below it"));
                }
            }
        }

        return uniqueRows.stream()
                .map(r -> new BidSlab(r.fromAmount(), r.increment()))
                .toList();
    }

    private static boolean withinSevenPercent(long minBid, long budget) {
        return BigInteger.valueOf(minBid).multiply(HUNDRED)
                .compareTo(BigInteger.valueOf(budget).multiply(SEVEN)) <= 0;
    }

    /** Accepts only JSON integer tokens fitting in 64-bit signed {@code long}; rejects decimals, strings and BigInteger. */
    private static Long asJsonLong(Object raw) {
        if (raw instanceof Integer i) {
            return i.longValue();
        }
        if (raw instanceof Long l) {
            return l;
        }
        return null;
    }

    private static Instant parseIsoInstantWithOffset(Object raw) {
        if (!(raw instanceof String s)) {
            return null;
        }
        try {
            return OffsetDateTime.parse(s, DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                    .toInstant()
                    .truncatedTo(ChronoUnit.MICROS);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static AuctionStatus parseStatus(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw) {
            case "DRAFT" -> AuctionStatus.DRAFT;
            case "LIVE" -> AuctionStatus.LIVE;
            case "COMPLETED" -> AuctionStatus.COMPLETED;
            default -> null;
        };
    }

    private static ParticipationRole parseRole(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw) {
            case "AUCTIONEER" -> ParticipationRole.AUCTIONEER;
            case "TEAM_OWNER" -> ParticipationRole.TEAM_OWNER;
            case "PLAYER" -> ParticipationRole.PLAYER;
            default -> null;
        };
    }

    private static Integer parseNonNegativeInt(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Map<String, String> error(String field, String message) {
        return Map.of("field", field, "message", message);
    }

    private static ApiException validationFailed(List<Map<String, String>> errors) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed.")
                .withProperty("fieldErrors", List.copyOf(errors));
    }
}

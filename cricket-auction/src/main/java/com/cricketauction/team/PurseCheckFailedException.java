package com.cricketauction.team;

import com.cricketauction.common.web.ApiException;
import org.springframework.http.HttpStatus;

/**
 * Thrown by {@link TeamPurses#recordPurchase(long, long, long)} when a team lacks remaining budget or
 * squad capacity (FEAT-006 BR-3). Extends {@link ApiException} (409 {@code PURSE_CHECK_FAILED}) so
 * {@code bidding} can catch it, roll back the sale transaction, and attach live {@code state}.
 */
public class PurseCheckFailedException extends ApiException {

    public static final String ERROR_CODE = "PURSE_CHECK_FAILED";

    public PurseCheckFailedException(long teamId) {
        super(HttpStatus.CONFLICT, ERROR_CODE,
                "Team " + teamId + " does not have enough remaining purse or squad capacity.");
    }
}

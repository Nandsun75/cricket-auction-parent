package com.cricketauction.player.internal;

import com.cricketauction.common.validation.RoundAmount;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.internal.BulkWorkbookReader.CellValue;
import com.cricketauction.player.internal.BulkWorkbookReader.Column;
import com.cricketauction.player.internal.BulkWorkbookReader.SheetRow;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Cell rules of a bulk upload row (FEAT-005 BR-6), the same rules as a single add (FEAT-004 BR-4) with
 * lenient role spellings. Messages never contain the cell value (BR-7).
 */
final class BulkRowValidator {

    static final String PHONE_MESSAGE = "must be up to ten digits";

    private static final int MAX_NAME_LENGTH = PlayerValidator.MAX_NAME_LENGTH;
    private static final Pattern DIGITS = Pattern.compile("^[0-9]+$");
    private static final Pattern PHONE = Pattern.compile("^[0-9]{1,10}$");
    /** BR-6 "not a name" (user, 2026-12-15): the same message as a single add (FEAT-004 BR-4). */
    static final String NOT_A_NAME = PlayerValidator.NOT_A_NAME;

    /** The outcome of one row: a valid player, or one or more errors. */
    record RowResult(int row, PlayerValidator.ValidPlayer player, List<BulkRowError> errors) {

        boolean valid() {
            return player != null;
        }
    }

    private BulkRowValidator() {
    }

    static RowResult validate(SheetRow sheetRow, long minBid, long budgetPerTeam) {
        int row = sheetRow.rowNumber();
        List<BulkRowError> errors = new ArrayList<>();

        CellValue firstNameCell = sheetRow.cell(Column.FIRST_NAME);
        String firstName = text(firstNameCell);
        if (firstName == null) {
            errors.add(new BulkRowError(row, "firstName", "must not be blank"));
        } else if (nameProblem(firstNameCell, firstName) != null) {
            errors.add(new BulkRowError(row, "firstName", nameProblem(firstNameCell, firstName)));
        } else if (length(firstName) > MAX_NAME_LENGTH) {
            errors.add(new BulkRowError(row, "firstName", "must be at most 30 characters"));
        }

        CellValue lastNameCell = sheetRow.cell(Column.LAST_NAME);
        String lastName = text(lastNameCell);
        if (lastName != null && nameProblem(lastNameCell, lastName) != null) {
            errors.add(new BulkRowError(row, "lastName", nameProblem(lastNameCell, lastName)));
        } else if (lastName != null && length(lastName) > MAX_NAME_LENGTH) {
            errors.add(new BulkRowError(row, "lastName", "must be at most 30 characters"));
        }

        PlayerRole role = role(text(sheetRow.cell(Column.ROLE)));
        if (role == null) {
            errors.add(new BulkRowError(row, "role", "must be Batsman, Bowler, All-rounder or Wicket-keeper"));
        }

        String phone = null;
        CellValue phoneCell = sheetRow.cell(Column.PHONE);
        if (phoneCell != null && !phoneCell.isBlank()) {
            phone = phone(phoneCell);
            if (phone == null) {
                errors.add(new BulkRowError(row, "phone", PHONE_MESSAGE));
            }
        }

        Long basePrice = null;
        CellValue priceCell = sheetRow.cell(Column.BASE_PRICE);
        if (priceCell != null && !priceCell.isBlank()) {
            basePrice = wholeNumber(priceCell);
            String problem = basePriceProblem(basePrice, minBid, budgetPerTeam);
            if (problem != null) {
                errors.add(new BulkRowError(row, "basePrice", problem));
            }
        }

        if (!errors.isEmpty()) {
            return new RowResult(row, null, List.copyOf(errors));
        }
        return new RowResult(row, new PlayerValidator.ValidPlayer(firstName, lastName, role, phone, basePrice),
                List.of());
    }

    /** Drops every non-letter and matches the enum names without underscores, ignoring case (BR-6, Q37). */
    static PlayerRole role(String raw) {
        if (raw == null) {
            return null;
        }
        StringBuilder letters = new StringBuilder();
        raw.codePoints().filter(Character::isLetter).forEach(letters::appendCodePoint);
        return switch (letters.toString().toUpperCase(Locale.ROOT)) {
            case "BATSMAN" -> PlayerRole.BATSMAN;
            case "BOWLER" -> PlayerRole.BOWLER;
            case "ALLROUNDER" -> PlayerRole.ALL_ROUNDER;
            case "WICKETKEEPER" -> PlayerRole.WICKET_KEEPER;
            default -> null;
        };
    }

    private static String basePriceProblem(Long basePrice, long minBid, long budgetPerTeam) {
        if (basePrice == null) {
            return "must be a whole number";
        }
        if (!RoundAmount.isRound(basePrice)) {
            return RoundAmount.MESSAGE;
        }
        if (basePrice < minBid) {
            return "must be at least the auction's min bid (" + format(minBid) + ")";
        }
        if (basePrice > budgetPerTeam) {
            return "must not exceed the team budget (" + format(budgetPerTeam) + ")";
        }
        return null;
    }

    /** A numeric cell's whole-number digits, or a text cell of digits only; otherwise null. */
    private static String digits(CellValue cell) {
        String raw = cell.text().strip();
        if (cell.numeric()) {
            try {
                BigDecimal number = new BigDecimal(raw);
                if (number.signum() < 0 || number.stripTrailingZeros().scale() > 0) {
                    return null;
                }
                return number.setScale(0).toPlainString();
            } catch (NumberFormatException | ArithmeticException e) {
                return null;
            }
        }
        return DIGITS.matcher(raw).matches() ? raw : null;
    }

    private static String phone(CellValue cell) {
        String digits = digits(cell);
        return digits != null && PHONE.matcher(digits).matches() ? digits : null;
    }

    private static Long wholeNumber(CellValue cell) {
        String digits = digits(cell);
        if (digits == null || digits.length() > 18) {
            return null;
        }
        return Long.parseLong(digits);
    }

    /** Trimmed text of a cell, or null when blank. A numeric cell is read as its plain number. */
    private static String text(CellValue cell) {
        if (cell == null || cell.isBlank()) {
            return null;
        }
        String raw = cell.text().strip();
        if (cell.numeric()) {
            try {
                return new BigDecimal(raw).stripTrailingZeros().toPlainString();
            } catch (NumberFormatException e) {
                return raw;
            }
        }
        return raw;
    }

    /**
     * BR-6: a TRUE/FALSE or error cell or a numeric cell (dates included) is not a name; a text cell follows the
     * single-add rules (TRUE, FALSE, digits only, then a leading digit). Returns the message, or null.
     */
    private static String nameProblem(CellValue cell, String trimmed) {
        if (cell.notText() || cell.numeric()) {
            return NOT_A_NAME;
        }
        return PlayerValidator.nameProblem(trimmed);
    }

    private static int length(String s) {
        return s.codePointCount(0, s.length());
    }

    private static String format(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }
}

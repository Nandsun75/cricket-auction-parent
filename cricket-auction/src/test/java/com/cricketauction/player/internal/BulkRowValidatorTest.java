package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.common.validation.RoundAmount;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.internal.BulkRowValidator.RowResult;
import com.cricketauction.player.internal.BulkWorkbookReader.CellValue;
import com.cricketauction.player.internal.BulkWorkbookReader.Column;
import com.cricketauction.player.internal.BulkWorkbookReader.SheetRow;
import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class BulkRowValidatorTest {

    private static final long MIN_BID = 1_000;
    private static final long BUDGET = 100_000;

    @Test
    void acceptsAFullValidRow() {
        RowResult result = validate(row(7)
                .text(Column.FIRST_NAME, "  Rohit ")
                .text(Column.LAST_NAME, "Sharma")
                .text(Column.ROLE, "Batsman")
                .number(Column.PHONE, "9876543210")
                .number(Column.BASE_PRICE, "2000"));

        assertThat(result.valid()).isTrue();
        assertThat(result.row()).isEqualTo(7);
        assertThat(result.player()).isEqualTo(new PlayerValidator.ValidPlayer(
                "Rohit", "Sharma", PlayerRole.BATSMAN, "9876543210", 2000L));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Batsman|BATSMAN", "BOWLER|BOWLER", "bowler|BOWLER", "All rounder|ALL_ROUNDER",
            "all-rounder|ALL_ROUNDER", "allRounder|ALL_ROUNDER", "Allrounder|ALL_ROUNDER",
            "ALL_ROUNDER|ALL_ROUNDER", "'  all_rounder  '|ALL_ROUNDER", "Wicket keeper|WICKET_KEEPER",
            "wicketkeeper|WICKET_KEEPER", "Wicket-Keeper|WICKET_KEEPER", "Wicket-keeper|WICKET_KEEPER",
            "WICKET_KEEPER|WICKET_KEEPER"})
    void acceptsRoleSpellings(String raw, PlayerRole expected) {
        assertThat(BulkRowValidator.role(raw)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Keeper", "WK", "Batter", "Bowling", " ", ""})
    void refusesOtherRoleWords(String raw) {
        RowResult result = validate(row(3).text(Column.FIRST_NAME, "A").text(Column.ROLE, raw));

        assertThat(result.valid()).isFalse();
        assertThat(result.errors()).extracting(BulkRowError::field).containsExactly("role");
    }

    @Test
    void reportsEveryFailingFieldOfARow() {
        RowResult result = validate(row(8)
                .text(Column.FIRST_NAME, "x".repeat(31))
                .text(Column.LAST_NAME, "y".repeat(31))
                .text(Column.ROLE, "Batsman")
                .number(Column.BASE_PRICE, "1500"));

        assertThat(result.player()).isNull();
        assertThat(result.errors()).containsExactly(
                new BulkRowError(8, "firstName", "must be at most 30 characters"),
                new BulkRowError(8, "lastName", "must be at most 30 characters"),
                new BulkRowError(8, "basePrice", RoundAmount.MESSAGE));
    }

    @Test
    void blankFirstNameFailsAndBlankLastNameIsNone() {
        assertThat(validate(row(3).text(Column.FIRST_NAME, "   ").text(Column.ROLE, "Bowler")).errors())
                .containsExactly(new BulkRowError(3, "firstName", "must not be blank"));
        assertThat(validate(row(3).text(Column.FIRST_NAME, "A").text(Column.LAST_NAME, " ")
                .text(Column.ROLE, "Bowler")).player().lastName()).isNull();
    }

    @Test
    void readsPhonesFromNumericAndTextCells() {
        assertThat(phoneOf(cellNumber("9876543210"))).isEqualTo("9876543210");
        assertThat(phoneOf(cellNumber("9.87654321E9"))).isEqualTo("9876543210");
        assertThat(phoneOf(new CellValue(" 9123456780 ", false))).isEqualTo("9123456780");
        assertThat(phoneOf(new CellValue("", false))).isNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "+91 98765 43210|false", "98765432101|false", "98765432101|true", "9876.5|true", "-98765|true",
            "98765-43210|false"})
    void refusesPhonesThatAreNotUpToTenDigitsWithoutEchoingThem(String raw, boolean numeric) {
        RowResult result = validate(row(4).text(Column.FIRST_NAME, "A").text(Column.ROLE, "Bowler")
                .cell(Column.PHONE, new CellValue(raw, numeric)));

        assertThat(result.errors()).singleElement().satisfies(e -> {
            assertThat(e.field()).isEqualTo("phone");
            assertThat(e.message()).isEqualTo("must be up to ten digits").doesNotContainPattern("[0-9]");
        });
    }

    @Test
    void checksBasePriceCells() {
        assertThat(priceOf(cellNumber("1000"))).isEqualTo(1000L);
        assertThat(priceOf(cellNumber("100000"))).isEqualTo(100_000L);
        assertThat(priceOf(new CellValue("5000", false))).isEqualTo(5000L);
        assertThat(priceOf(new CellValue(" ", false))).isNull();

        assertThat(priceError(cellNumber("0"))).isEqualTo(RoundAmount.MESSAGE);
        assertThat(priceError(cellNumber("2500"))).isEqualTo(RoundAmount.MESSAGE);
        assertThat(priceError(cellNumber("900"))).contains("min bid");
        assertThat(priceError(cellNumber("200000"))).contains("team budget");
        assertThat(priceError(cellNumber("2000.5"))).isEqualTo("must be a whole number");
        assertThat(priceError(new CellValue("2k", false))).isEqualTo("must be a whole number");
        assertThat(priceError(new CellValue("2000.0", false))).isEqualTo("must be a whole number");
        assertThat(priceError(new CellValue("99999999999999999999", false))).isEqualTo("must be a whole number");
    }

    @Test
    void refusesTrueFalseAndErrorCellsInNameColumns() {
        RowResult result = validate(row(4)
                .cell(Column.FIRST_NAME, new CellValue("TRUE", false, true))
                .cell(Column.LAST_NAME, new CellValue("FALSE", false, true))
                .text(Column.ROLE, "Batsman"));

        assertThat(result.player()).isNull();
        assertThat(result.errors()).containsExactly(
                new BulkRowError(4, "firstName", BulkRowValidator.NOT_A_NAME),
                new BulkRowError(4, "lastName", BulkRowValidator.NOT_A_NAME));
        assertThat(validate(row(5).cell(Column.FIRST_NAME, new CellValue("#N/A", false, true))
                .text(Column.ROLE, "Bowler")).errors())
                .containsExactly(new BulkRowError(5, "firstName", BulkRowValidator.NOT_A_NAME));
    }

    @ParameterizedTest
    @ValueSource(strings = {"TRUE", "true", " False ", "12345", "007", "1,000", "12.5", "+91 98765", "-5", "1 2 3"})
    void refusesTextThatIsNotAName(String raw) {
        assertThat(validate(row(3).text(Column.FIRST_NAME, raw).text(Column.ROLE, "Bowler")).errors())
                .containsExactly(new BulkRowError(3, "firstName", BulkRowValidator.NOT_A_NAME));
        assertThat(validate(row(3).text(Column.FIRST_NAME, "Virat").text(Column.LAST_NAME, raw)
                .text(Column.ROLE, "Bowler")).errors())
                .containsExactly(new BulkRowError(3, "lastName", BulkRowValidator.NOT_A_NAME));
    }

    @ParameterizedTest
    @ValueSource(strings = {"12345", "7.0", "45000"})
    void refusesNumericNameCellsIncludingDates(String raw) {
        assertThat(validate(row(2).number(Column.FIRST_NAME, raw).text(Column.ROLE, "Bowler")).errors())
                .containsExactly(new BulkRowError(2, "firstName", BulkRowValidator.NOT_A_NAME));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2Pac", "7 Sharma", "9th"})
    void refusesTextStartingWithADigit(String raw) {
        String message = "must not start with a number";
        assertThat(validate(row(2).text(Column.FIRST_NAME, raw).text(Column.ROLE, "Bowler")).errors())
                .containsExactly(new BulkRowError(2, "firstName", message));
        assertThat(validate(row(3).text(Column.FIRST_NAME, "Virat").text(Column.LAST_NAME, raw)
                .text(Column.ROLE, "Bowler")).errors())
                .containsExactly(new BulkRowError(3, "lastName", message));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Rohit2", "Trueman", "True Blue", "A", "O'Brien", "Jean-Luc"})
    void acceptsNamesWithALetter(String raw) {
        assertThat(validate(row(2).text(Column.FIRST_NAME, raw).text(Column.LAST_NAME, raw)
                .text(Column.ROLE, "Bowler")).player().firstName()).isEqualTo(raw);
    }

    private static String phoneOf(CellValue phone) {
        return validate(row(2).text(Column.FIRST_NAME, "A").text(Column.ROLE, "Bowler").cell(Column.PHONE, phone))
                .player().phone();
    }

    private static Long priceOf(CellValue price) {
        return validate(row(2).text(Column.FIRST_NAME, "A").text(Column.ROLE, "Bowler")
                .cell(Column.BASE_PRICE, price)).player().basePrice();
    }

    private static String priceError(CellValue price) {
        RowResult result = validate(row(2).text(Column.FIRST_NAME, "A").text(Column.ROLE, "Bowler")
                .cell(Column.BASE_PRICE, price));
        assertThat(result.errors()).singleElement().satisfies(e -> assertThat(e.field()).isEqualTo("basePrice"));
        return result.errors().getFirst().message();
    }

    private static CellValue cellNumber(String raw) {
        return new CellValue(raw, true);
    }

    private static RowResult validate(RowBuilder row) {
        return BulkRowValidator.validate(new SheetRow(row.number, row.cells), MIN_BID, BUDGET);
    }

    private static RowBuilder row(int number) {
        return new RowBuilder(number);
    }

    private static final class RowBuilder {

        final int number;
        final Map<Column, CellValue> cells = new EnumMap<>(Column.class);

        RowBuilder(int number) {
            this.number = number;
        }

        RowBuilder text(Column column, String value) {
            return cell(column, new CellValue(value, false));
        }

        RowBuilder number(Column column, String value) {
            return cell(column, new CellValue(value, true));
        }

        RowBuilder cell(Column column, CellValue value) {
            cells.put(column, value);
            return this;
        }
    }
}

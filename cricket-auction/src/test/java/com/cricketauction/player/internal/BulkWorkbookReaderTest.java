package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.internal.BulkWorkbookReader.CellValue;
import com.cricketauction.player.internal.BulkWorkbookReader.Column;
import com.cricketauction.player.internal.BulkWorkbookReader.SheetRow;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class BulkWorkbookReaderTest {

    @Test
    void readsKnownColumnsWithLenientHeadersAndExcelRowNumbers() {
        byte[] file = BulkXlsx.of(
                Arrays.asList("BASEPRICE", "Role", "First Name", "City", "last_name", "Phone"),
                Arrays.asList(2000, "Batsman", "Rohit", "Mumbai", "Sharma", 9876543210L),
                null,
                Arrays.asList(null, "Bowler", "Jasprit", null, null, "9123456780"));

        List<SheetRow> rows = BulkWorkbookReader.read(file);

        assertThat(rows).extracting(SheetRow::rowNumber).containsExactly(2, 4);
        SheetRow first = rows.getFirst();
        assertThat(first.cell(Column.FIRST_NAME)).isEqualTo(new CellValue("Rohit", false));
        assertThat(first.cell(Column.LAST_NAME)).isEqualTo(new CellValue("Sharma", false));
        assertThat(first.cell(Column.ROLE)).isEqualTo(new CellValue("Batsman", false));
        assertThat(first.cell(Column.BASE_PRICE).numeric()).isTrue();
        assertThat(first.cell(Column.PHONE).numeric()).isTrue();
        assertThat(first.cells()).doesNotContainKey(null).hasSize(5);
        assertThat(rows.get(1).cell(Column.PHONE)).isEqualTo(new CellValue("9123456780", false));
        assertThat(rows.get(1).cell(Column.BASE_PRICE)).isNull();
    }

    @Test
    void marksTrueFalseAndErrorCellsAsNotText() {
        byte[] file = BulkXlsx.of(
                List.of("firstName", "lastName", "role"),
                List.of(true, false, "Batsman"),
                List.of(FormulaError.NA, "Sharma", "Bowler"));

        List<SheetRow> rows = BulkWorkbookReader.read(file);

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).cell(Column.FIRST_NAME)).isEqualTo(new CellValue("TRUE", false, true));
        assertThat(rows.get(0).cell(Column.LAST_NAME)).isEqualTo(new CellValue("FALSE", false, true));
        assertThat(rows.get(1).cell(Column.FIRST_NAME).notText()).isTrue();
        assertThat(rows.get(1).cell(Column.LAST_NAME).notText()).isFalse();
    }

    @Test
    void readsInlineStringCells() {
        byte[] file = BulkXlsx.inline(List.of("firstName", "role"), List.of("Hardik", "All-rounder"));

        List<SheetRow> rows = BulkWorkbookReader.read(file);

        assertThat(rows).singleElement().satisfies(r -> {
            assertThat(r.cell(Column.FIRST_NAME).text()).isEqualTo("Hardik");
            assertThat(r.cell(Column.ROLE).text()).isEqualTo("All-rounder");
        });
    }

    @Test
    void skipsRowsWhoseKnownCellsAreBlankAndDoesNotCountThem() {
        byte[] file = BulkXlsx.of(
                List.of("firstName", "role", "notes"),
                Arrays.asList("  ", null, "only an ignored column"),
                List.of("A", "Batsman"));

        assertThat(BulkWorkbookReader.read(file)).extracting(SheetRow::rowNumber).containsExactly(3);
    }

    @Test
    void readsOnlyTheFirstSheet() throws Exception {
        XSSFWorkbook workbook = new XSSFWorkbook();
        var first = workbook.createSheet("First");
        first.createRow(0).createCell(0).setCellValue("firstName");
        first.getRow(0).createCell(1).setCellValue("role");
        first.createRow(1).createCell(0).setCellValue("One");
        first.getRow(1).createCell(1).setCellValue("Bowler");
        var second = workbook.createSheet("Second");
        second.createRow(0).createCell(0).setCellValue("firstName");
        second.getRow(0).createCell(1).setCellValue("role");
        second.createRow(1).createCell(0).setCellValue("Two");
        second.getRow(1).createCell(1).setCellValue("Bowler");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        workbook.write(out);
        workbook.close();

        assertThat(BulkWorkbookReader.read(out.toByteArray())).singleElement()
                .satisfies(r -> assertThat(r.cell(Column.FIRST_NAME).text()).isEqualTo("One"));
    }

    @Test
    void refusesHeadersWithoutRequiredColumnsOrWithAColumnTwice() {
        assertInvalid(BulkXlsx.of(List.of("lastName", "role"), List.of("X", "Batsman")), "firstName");
        assertInvalid(BulkXlsx.of(List.of("firstName", "phone"), List.of("X", "1")), "role");
        assertInvalid(BulkXlsx.of(List.of("firstName", "role", "First Name"), List.of("X", "Batsman", "Y")),
                "firstName");
        assertInvalid(BulkXlsx.of(null, List.of("firstName", "role"), List.of("X", "Batsman")), "firstName");
    }

    @Test
    void refusesHeaderOnlyFilesAndMoreThanAThousandRowsButTakesExactlyAThousand() {
        assertInvalid(BulkXlsx.of(List.of("firstName", "role")), "1 to 1,000");
        assertInvalid(BulkXlsx.validRows(1001), "1 to 1,000");
        assertThat(BulkWorkbookReader.read(BulkXlsx.validRows(1000))).hasSize(1000)
                .last().satisfies(r -> assertThat(r.rowNumber()).isEqualTo(1001));
    }

    @Test
    void refusesContentThatIsNotAnXlsxWorkbook() throws Exception {
        assertInvalid("firstName,role\nA,Batsman\n".getBytes(StandardCharsets.UTF_8), "readable");
        assertInvalid("%PDF-1.7\n%âãÏÓ\n1 0 obj".getBytes(StandardCharsets.ISO_8859_1), "readable");
        assertInvalid(new byte[0], "readable");
        byte[] valid = BulkXlsx.validRows(2);
        assertInvalid(Arrays.copyOf(valid, valid.length / 2), "readable");

        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(zip)) {
            out.putNextEntry(new ZipEntry("hello.txt"));
            out.write("not a workbook".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        assertInvalid(zip.toByteArray(), "readable");
    }

    @Test
    void refusesFilesOverFiveMegabytesBeforeReadingThem() {
        byte[] tooBig = new byte[(int) BulkWorkbookReader.MAX_FILE_BYTES + 1];

        assertThatThrownBy(() -> BulkWorkbookReader.read(tooBig))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
                    assertThat(e.errorCode()).isEqualTo("BULK_FILE_TOO_LARGE");
                });
    }

    @Test
    void refusesAZipBomb() throws Exception {
        byte[] valid = BulkXlsx.validRows(1);
        ByteArrayOutputStream bomb = new ByteArrayOutputStream();
        try (var in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(valid));
             ZipOutputStream out = new ZipOutputStream(bomb)) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                out.putNextEntry(new ZipEntry(entry.getName()));
                if (entry.getName().endsWith("sheet1.xml")) {
                    byte[] sheet = in.readAllBytes();
                    String xml = new String(sheet, StandardCharsets.UTF_8);
                    String padding = " ".repeat(1024 * 1024);
                    List<String> parts = new ArrayList<>();
                    for (int i = 0; i < 80; i++) {
                        parts.add(padding);
                    }
                    xml = xml.replace("<sheetData>", "<sheetData>" + String.join("", parts));
                    out.write(xml.getBytes(StandardCharsets.UTF_8));
                } else {
                    out.write(in.readAllBytes());
                }
                out.closeEntry();
            }
        }

        assertInvalid(bomb.toByteArray(), "readable");
    }

    private static void assertInvalid(byte[] file, String detailPart) {
        assertThatThrownBy(() -> BulkWorkbookReader.read(file))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.errorCode()).isEqualTo("BULK_FILE_INVALID");
                    assertThat(e.getMessage()).contains(detailPart);
                });
    }
}

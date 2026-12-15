package com.cricketauction.player.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.List;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/**
 * Builds .xlsx test files. Each row is a list of cells: a {@link String} is a text cell, a {@link Number} a
 * numeric cell, a {@link Boolean} a TRUE/FALSE cell, a {@link FormulaError} an error cell, {@code null} no
 * cell. A {@code null} row leaves that Excel row empty.
 */
final class BulkXlsx {

    private BulkXlsx() {
    }

    static byte[] of(List<?>... rows) {
        return build(new XSSFWorkbook(), Arrays.asList(rows));
    }

    static byte[] of(List<List<?>> rows) {
        return build(new XSSFWorkbook(), rows);
    }

    /** Same, written with inline strings (streaming writer). */
    static byte[] inline(List<?>... rows) {
        return build(new SXSSFWorkbook(), Arrays.asList(rows));
    }

    private static byte[] build(Workbook workbook, List<? extends List<?>> rows) {
        try (workbook; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("Players");
            for (int r = 0; r < rows.size(); r++) {
                List<?> cells = rows.get(r);
                if (cells == null) {
                    continue;
                }
                Row row = sheet.createRow(r);
                for (int c = 0; c < cells.size(); c++) {
                    Object value = cells.get(c);
                    if (value == null) {
                        continue;
                    }
                    Cell cell = row.createCell(c);
                    if (value instanceof Number n) {
                        cell.setCellValue(n.doubleValue());
                    } else if (value instanceof Boolean b) {
                        cell.setCellValue(b);
                    } else if (value instanceof FormulaError e) {
                        cell.setCellErrorValue(e.getCode());
                    } else {
                        cell.setCellValue(value.toString());
                    }
                }
            }
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A header plus {@code count} valid rows {@code "P<i>", "BATSMAN"} without phone. */
    static byte[] validRows(int count) {
        List<List<?>> rows = new java.util.ArrayList<>();
        rows.add(List.of("firstName", "role"));
        for (int i = 1; i <= count; i++) {
            rows.add(List.of("P" + i, "Batsman"));
        }
        return of(rows);
    }
}

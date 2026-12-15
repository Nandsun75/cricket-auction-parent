package com.cricketauction.functional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes minimal but genuine Office Open XML workbooks ({@code .xlsx}) with nothing but {@code java.util.zip}, so the
 * FEAT-005 functional tests need no spreadsheet library and do not depend on the one the application uses
 * (agreed with Sunil, 2026-12-14). Text cells go through the shared-strings table like Excel writes them.
 *
 * <p>Cell values in a row list: {@code String} = text cell, {@code Number} = numeric cell, {@code null} = no cell,
 * or one of the special cells built by {@link #formula}, {@link #bool} and {@link #error}. A {@code null} row in the
 * rows list leaves that Excel row out entirely (a blank row). Rows start at Excel row 2 (the header is row 1).
 *
 * <p>Owned by the functional-tester agent; never imports application classes.
 */
final class XlsxBuilder {

    private static final SecureRandom RANDOM = new SecureRandom();

    /** A cell that is not plain text or a number. */
    record Special(String type, String formula, String cachedValue) {}

    static Special formula(String formula, String cachedNumber) {
        return new Special("formula", formula, cachedNumber);
    }

    static Special stringFormula(String formula, String cachedText) {
        return new Special("strFormula", formula, cachedText);
    }

    static Special bool(boolean value) {
        return new Special("b", null, value ? "1" : "0");
    }

    static Special error(String errorText) {
        return new Special("e", null, errorText);
    }

    /** One worksheet: its name and its Excel rows (index 0 = Excel row 1). */
    record Sheet(String name, List<List<Object>> rows) {}

    private final List<Sheet> sheets = new ArrayList<>();
    private int paddingBytes = -1;
    private int bombBytes = 0;

    private XlsxBuilder() {}

    static XlsxBuilder workbook() {
        return new XlsxBuilder();
    }

    /** Adds a sheet whose row 1 is {@code header} and whose next rows are {@code rows} (null = blank row). */
    XlsxBuilder sheet(String name, List<String> header, List<List<Object>> rows) {
        List<List<Object>> all = new ArrayList<>();
        all.add(header == null ? null : new ArrayList<>(header));
        all.addAll(rows);
        sheets.add(new Sheet(name, all));
        return this;
    }

    /** Adds a sheet given every Excel row from row 1 (null = blank row). */
    XlsxBuilder rawSheet(String name, List<List<Object>> allRows) {
        sheets.add(new Sheet(name, new ArrayList<>(allRows)));
        return this;
    }

    /** Appends an extra stored (uncompressed) random part so the file grows by about this many bytes. */
    XlsxBuilder padding(int bytes) {
        this.paddingBytes = bytes;
        return this;
    }

    /** Puts this many whitespace bytes inside the first sheet's XML (compresses about 1000:1: a zip bomb). */
    XlsxBuilder bomb(int uncompressedBytes) {
        this.bombBytes = uncompressedBytes;
        return this;
    }

    byte[] build() {
        if (sheets.isEmpty()) {
            throw new IllegalStateException("no sheet");
        }
        Map<String, Integer> shared = new LinkedHashMap<>();
        List<String> sheetXml = new ArrayList<>();
        for (int i = 0; i < sheets.size(); i++) {
            sheetXml.add(sheetXml(sheets.get(i), shared, i == 0 ? bombBytes : 0));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.setLevel(Deflater.BEST_COMPRESSION);
            put(zip, "[Content_Types].xml", contentTypes());
            put(zip, "_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">\
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>\
                    </Relationships>""");
            put(zip, "xl/workbook.xml", workbookXml());
            put(zip, "xl/_rels/workbook.xml.rels", workbookRels());
            for (int i = 0; i < sheetXml.size(); i++) {
                put(zip, "xl/worksheets/sheet" + (i + 1) + ".xml", sheetXml.get(i));
            }
            put(zip, "xl/sharedStrings.xml", sharedStringsXml(shared));
            if (paddingBytes > 0) {
                byte[] pad = new byte[paddingBytes];
                RANDOM.nextBytes(pad);
                ZipEntry entry = new ZipEntry("docProps/padding.bin");
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(pad.length);
                entry.setCompressedSize(pad.length);
                CRC32 crc = new CRC32();
                crc.update(pad);
                entry.setCrc(crc.getValue());
                zip.putNextEntry(entry);
                zip.write(pad);
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** Builds the workbook padded so that the file is exactly {@code targetBytes} long. */
    byte[] buildOfExactSize(int targetBytes) {
        int pad = Math.max(1, targetBytes - build().length - 100);
        for (int attempt = 0; attempt < 5; attempt++) {
            padding(pad);
            byte[] bytes = build();
            if (bytes.length == targetBytes) {
                return bytes;
            }
            pad += targetBytes - bytes.length;
        }
        throw new IllegalStateException("could not reach exactly " + targetBytes + " bytes");
    }

    // ------------------------------------------------------------------------------------------- parts

    private String contentTypes() {
        StringBuilder sb = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">\
                <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>\
                <Default Extension="xml" ContentType="application/xml"/>\
                <Default Extension="bin" ContentType="application/octet-stream"/>\
                <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>\
                <Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>""");
        for (int i = 1; i <= sheets.size(); i++) {
            sb.append("<Override PartName=\"/xl/worksheets/sheet").append(i)
                    .append(".xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>");
        }
        return sb.append("</Types>").toString();
    }

    private String workbookXml() {
        StringBuilder sb = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" \
                xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>""");
        for (int i = 1; i <= sheets.size(); i++) {
            sb.append("<sheet name=\"").append(escape(sheets.get(i - 1).name())).append("\" sheetId=\"").append(i)
                    .append("\" r:id=\"rId").append(i).append("\"/>");
        }
        return sb.append("</sheets></workbook>").toString();
    }

    private String workbookRels() {
        StringBuilder sb = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""");
        int i = 1;
        for (; i <= sheets.size(); i++) {
            sb.append("<Relationship Id=\"rId").append(i)
                    .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet")
                    .append(i).append(".xml\"/>");
        }
        sb.append("<Relationship Id=\"rId").append(i)
                .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings\" Target=\"sharedStrings.xml\"/>");
        return sb.append("</Relationships>").toString();
    }

    private static String sheetXml(Sheet sheet, Map<String, Integer> shared, int bomb) {
        StringBuilder sb = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""");
        List<List<Object>> rows = sheet.rows();
        for (int r = 0; r < rows.size(); r++) {
            List<Object> cells = rows.get(r);
            if (cells == null) {
                continue;
            }
            int excelRow = r + 1;
            sb.append("<row r=\"").append(excelRow).append("\">");
            for (int c = 0; c < cells.size(); c++) {
                Object value = cells.get(c);
                if (value == null) {
                    continue;
                }
                String ref = column(c) + excelRow;
                if (value instanceof String text) {
                    int index = shared.computeIfAbsent(text, k -> shared.size());
                    sb.append("<c r=\"").append(ref).append("\" t=\"s\"><v>").append(index).append("</v></c>");
                } else if (value instanceof Number number) {
                    sb.append("<c r=\"").append(ref).append("\"><v>").append(numberText(number)).append("</v></c>");
                } else if (value instanceof Special special) {
                    sb.append(specialCell(ref, special));
                } else {
                    throw new IllegalArgumentException("unsupported cell " + value);
                }
            }
            sb.append("</row>");
            if (r == 0 && bomb > 0) {
                char[] spaces = new char[bomb];
                Arrays.fill(spaces, ' ');
                sb.append(spaces);
            }
        }
        return sb.append("</sheetData></worksheet>").toString();
    }

    private static String specialCell(String ref, Special special) {
        return switch (special.type()) {
            case "formula" -> "<c r=\"" + ref + "\"><f>" + escape(special.formula()) + "</f><v>"
                    + special.cachedValue() + "</v></c>";
            case "strFormula" -> "<c r=\"" + ref + "\" t=\"str\"><f>" + escape(special.formula()) + "</f><v>"
                    + escape(special.cachedValue()) + "</v></c>";
            case "b" -> "<c r=\"" + ref + "\" t=\"b\"><v>" + special.cachedValue() + "</v></c>";
            case "e" -> "<c r=\"" + ref + "\" t=\"e\"><v>" + escape(special.cachedValue()) + "</v></c>";
            default -> throw new IllegalArgumentException(special.type());
        };
    }

    private static String sharedStringsXml(Map<String, Integer> shared) {
        StringBuilder sb = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count=\"""");
        sb.append(shared.size()).append("\" uniqueCount=\"").append(shared.size()).append("\">");
        for (String text : shared.keySet()) {
            sb.append("<si><t xml:space=\"preserve\">").append(escape(text)).append("</t></si>");
        }
        return sb.append("</sst>").toString();
    }

    private static String numberText(Number number) {
        if (number instanceof Double || number instanceof Float) {
            double d = number.doubleValue();
            if (d == Math.rint(d) && !Double.isInfinite(d)) {
                return Long.toString((long) d);
            }
            return java.math.BigDecimal.valueOf(d).toPlainString();
        }
        return number.toString();
    }

    static String column(int index) {
        StringBuilder sb = new StringBuilder();
        int n = index + 1;
        while (n > 0) {
            int rem = (n - 1) % 26;
            sb.insert(0, (char) ('A' + rem));
            n = (n - 1) / 26;
        }
        return sb.toString();
    }

    private static String escape(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (char ch : text.toCharArray()) {
            switch (ch) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                default -> sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static void put(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}

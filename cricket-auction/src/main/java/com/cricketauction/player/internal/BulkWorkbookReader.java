package com.cricketauction.player.internal;

import com.cricketauction.common.web.ApiException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.poifs.filesystem.FileMagic;
import org.apache.poi.util.XMLHelper;
import org.apache.poi.xssf.eventusermodel.ReadOnlySharedStringsTable;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.springframework.http.HttpStatus;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Reads the first sheet of a bulk upload workbook as a stream (FEAT-005 BR-3..BR-5). Only {@code .xlsx}
 * content is accepted, whatever the file name. Formulas are never evaluated: a cell's stored value is read
 * as it is. Zip-bomb limits are set through {@link ZipSecureFile}.
 */
final class BulkWorkbookReader {

    static final long MAX_FILE_BYTES = 5_242_880L;
    static final int MAX_ROWS = 1000;

    private static final long MAX_ZIP_ENTRY_BYTES = 64L * 1024 * 1024;

    static {
        ZipSecureFile.setMinInflateRatio(0.01d);
        ZipSecureFile.setMaxEntrySize(MAX_ZIP_ENTRY_BYTES);
    }

    /** The known columns of the header row (BR-4). */
    enum Column {
        FIRST_NAME("firstName"),
        LAST_NAME("lastName"),
        ROLE("role"),
        PHONE("phone"),
        BASE_PRICE("basePrice");

        final String fieldName;

        Column(String fieldName) {
            this.fieldName = fieldName;
        }

        static Column fromHeader(String text) {
            if (text == null) {
                return null;
            }
            String key = text.replaceAll("[\\s_-]", "").toLowerCase(Locale.ROOT);
            for (Column column : values()) {
                if (column.fieldName.toLowerCase(Locale.ROOT).equals(key)) {
                    return column;
                }
            }
            return null;
        }
    }

    /**
     * A cell's stored value: text as written, or the raw number of a numeric cell. {@code notText} marks a
     * TRUE/FALSE cell or an error cell ({@code #N/A}, ...): its text is what Excel shows, but it is not text.
     */
    record CellValue(String text, boolean numeric, boolean notText) {

        CellValue(String text, boolean numeric) {
            this(text, numeric, false);
        }

        boolean isBlank() {
            return text == null || text.isBlank();
        }
    }

    /** One player row (a row after the header with at least one non-blank known cell). */
    record SheetRow(int rowNumber, Map<Column, CellValue> cells) {

        CellValue cell(Column column) {
            return cells.get(column);
        }
    }

    private BulkWorkbookReader() {
    }

    /** Reads the player rows, or throws 413 {@code BULK_FILE_TOO_LARGE} / 400 {@code BULK_FILE_INVALID}. */
    static List<SheetRow> read(byte[] bytes) {
        if (bytes.length > MAX_FILE_BYTES) {
            throw tooLarge();
        }
        if (bytes.length == 0 || FileMagic.valueOf(bytes) != FileMagic.OOXML) {
            throw unreadable();
        }
        List<SheetRow> rows;
        try (OPCPackage pkg = OPCPackage.open(new ByteArrayInputStream(bytes))) {
            rows = readFirstSheet(pkg);
        } catch (ApiException e) {
            throw e;
        } catch (SAXException e) {
            if (e.getCause() instanceof ApiException api) {
                throw api;
            }
            throw unreadable();
        } catch (Exception e) {
            throw unreadable();
        }
        if (rows.isEmpty()) {
            throw rowCount();
        }
        return rows;
    }

    private static List<SheetRow> readFirstSheet(OPCPackage pkg) throws Exception {
        XSSFReader reader = new XSSFReader(pkg);
        ReadOnlySharedStringsTable strings = new ReadOnlySharedStringsTable(pkg, false);
        Iterator<InputStream> sheets = reader.getSheetsData();
        if (!sheets.hasNext()) {
            throw unreadable();
        }
        SheetHandler handler = new SheetHandler(strings);
        try (InputStream sheet = sheets.next()) {
            XMLReader xml = XMLHelper.newXMLReader();
            xml.setContentHandler(handler);
            xml.parse(new InputSource(sheet));
        }
        handler.finish();
        return handler.rows;
    }

    static ApiException tooLarge() {
        return new ApiException(HttpStatus.CONTENT_TOO_LARGE, "BULK_FILE_TOO_LARGE", "File must be at most 5 MB.");
    }

    private static ApiException unreadable() {
        return invalid("File must be a readable .xlsx workbook.");
    }

    private static ApiException rowCount() {
        return invalid("File must contain 1 to 1,000 player rows.");
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "BULK_FILE_INVALID", detail);
    }

    /** SAX handler over the sheet XML: rows, cells ({@code <c r t>}), values ({@code <v>}, inline {@code <t>}). */
    private static final class SheetHandler extends DefaultHandler {

        private final ReadOnlySharedStringsTable strings;
        private final List<SheetRow> rows = new ArrayList<>();
        private final Map<Integer, Column> headerColumns = new java.util.HashMap<>();

        private boolean headerDone;
        private int rowNumber;
        private int columnIndex;
        private Map<Integer, CellValue> rowCells = new java.util.HashMap<>();

        private String cellType;
        private boolean inValue;
        private boolean inInlineText;
        private final StringBuilder value = new StringBuilder();
        private final StringBuilder inline = new StringBuilder();

        SheetHandler(ReadOnlySharedStringsTable strings) {
            this.strings = strings;
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            String name = localName == null || localName.isEmpty() ? qName : localName;
            switch (name) {
                case "row" -> {
                    String r = attributes.getValue("r");
                    rowNumber = r == null ? rowNumber + 1 : Integer.parseInt(r);
                    columnIndex = -1;
                    rowCells = new java.util.HashMap<>();
                }
                case "c" -> {
                    String ref = attributes.getValue("r");
                    columnIndex = ref == null ? columnIndex + 1 : columnIndex(ref);
                    cellType = attributes.getValue("t");
                    value.setLength(0);
                    inline.setLength(0);
                }
                case "v" -> inValue = true;
                case "t" -> inInlineText = "inlineStr".equals(cellType);
                default -> {
                    // other elements (formulas, styles, ...) are ignored
                }
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            if (inValue) {
                value.append(ch, start, length);
            } else if (inInlineText) {
                inline.append(ch, start, length);
            }
        }

        @Override
        public void endElement(String uri, String localName, String qName) throws SAXException {
            String name = localName == null || localName.isEmpty() ? qName : localName;
            switch (name) {
                case "v" -> inValue = false;
                case "t" -> inInlineText = false;
                case "c" -> rowCells.put(columnIndex, cellValue());
                case "row" -> endRow();
                default -> {
                    // nothing to do
                }
            }
        }

        private CellValue cellValue() {
            String raw = value.toString();
            if (cellType == null || "n".equals(cellType)) {
                return new CellValue(raw.isEmpty() ? null : raw, true);
            }
            return switch (cellType) {
                case "s" -> new CellValue(raw.isEmpty() ? null : strings.getItemAt(Integer.parseInt(raw.strip()))
                        .getString(), false);
                case "inlineStr" -> new CellValue(inline.toString(), false);
                case "b" -> new CellValue("1".equals(raw) ? "TRUE" : "FALSE", false, true);
                case "e" -> new CellValue(raw, false, true);
                default -> new CellValue(raw, false);
            };
        }

        private void endRow() throws SAXException {
            if (!headerDone) {
                headerDone = true;
                if (rowNumber == 1) {
                    readHeader();
                    return;
                }
                checkHeader();
            }
            Map<Column, CellValue> cells = new EnumMap<>(Column.class);
            boolean anyValue = false;
            for (Map.Entry<Integer, Column> header : headerColumns.entrySet()) {
                CellValue cell = rowCells.get(header.getKey());
                if (cell != null) {
                    cells.put(header.getValue(), cell);
                    anyValue |= !cell.isBlank();
                }
            }
            if (!anyValue) {
                return;
            }
            if (rows.size() == MAX_ROWS) {
                throw new SAXException(rowCount());
            }
            rows.add(new SheetRow(rowNumber, cells));
        }

        private void readHeader() throws SAXException {
            Map<Column, Integer> seen = new EnumMap<>(Column.class);
            for (Map.Entry<Integer, CellValue> cell : new java.util.TreeMap<>(rowCells).entrySet()) {
                Column column = Column.fromHeader(cell.getValue().text());
                if (column == null) {
                    continue;
                }
                if (seen.containsKey(column)) {
                    throw new SAXException(invalid("Column " + column.fieldName + " appears more than once."));
                }
                seen.put(column, cell.getKey());
                headerColumns.put(cell.getKey(), column);
            }
            checkHeader();
        }

        private void checkHeader() throws SAXException {
            for (Column required : List.of(Column.FIRST_NAME, Column.ROLE)) {
                if (!headerColumns.containsValue(required)) {
                    throw new SAXException(invalid("Required column " + required.fieldName + " is missing."));
                }
            }
        }

        void finish() throws SAXException {
            if (!headerDone) {
                checkHeader();
            }
        }

        private static int columnIndex(String ref) {
            int index = 0;
            for (int i = 0; i < ref.length(); i++) {
                char c = ref.charAt(i);
                if (c < 'A' || c > 'Z') {
                    break;
                }
                index = index * 26 + (c - 'A' + 1);
            }
            return index - 1;
        }
    }
}

package Receipt;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Shared layout for the 80 mm receipt roll, including raster-only jobs. */
public final class ReceiptPaper {
    static final double LEFT_MARGIN_MM = 7.5;
    private static final int LEFT_MARGIN_DOTS = (int) (LEFT_MARGIN_MM * 8);
    private static final int COLUMNS = 40;
    public static final int CONTENT_DOTS = COLUMNS * 12; // Font A, 12 dots per column

    private ReceiptPaper() { }

    public static void initialize(ByteArrayOutputStream out) {
        // Keep centered graphics and the 40 text columns in the same area after the filing margin.
        out.writeBytes(new byte[]{
                0x1B, 0x40,                          // ESC @
                0x1D, 0x4C, LEFT_MARGIN_DOTS, 0,      // GS L
                0x1D, 0x57, (byte) CONTENT_DOTS, (byte) (CONTENT_DOTS >> 8), // GS W
                0x1B, 0x4D, 0                        // ESC M, standard font
        });
    }

    // Some printers ignore the left margin for left-justified text. Use the
    // same centering as the logo, padding short rows to preserve their columns.
    static void writeRows(ByteArrayOutputStream out, String text) {
        out.writeBytes(new byte[]{0x1B, 0x61, 1});
        text.lines().forEach(line -> {
            byte[] row = line.getBytes(StandardCharsets.US_ASCII);
            if (row.length == 0) out.write('\n');
            for (int offset = 0; offset < row.length; offset += COLUMNS) {
                int length = Math.min(COLUMNS, row.length - offset);
                out.write(row, offset, length);
                for (int i = length; i < COLUMNS; i++) out.write(' ');
                out.write('\n');
            }
        });
    }

    public static byte[] statementJob(String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        initialize(out);
        ReceiptPaper.writeRows(out, text);
        out.writeBytes("\n\n\n\u001dVB\0".getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }
}

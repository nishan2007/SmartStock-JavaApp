package Receipt;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ReceiptPaperTest {
    @Test void centersTheWholeTextBlockWithoutMovingShortRowsOrBlankLines() {
        var bytes = new ByteArrayOutputStream();
        String total = "Total" + " ".repeat(31) + "$750";
        ReceiptPaper.writeRows(bytes, "Blue Pen\n\n" + total + "\n");
        assertEquals("\033a\001Blue Pen" + " ".repeat(32) + "\n\n" + total + "\n",
                bytes.toString(StandardCharsets.US_ASCII));
    }

    static void assertRollLayout(byte[] job, String text) {
        String data = new String(job, StandardCharsets.US_ASCII);
        org.junit.jupiter.api.Assertions.assertArrayEquals(
                new byte[]{27, 64, 29, 76, 60, 0, 29, 87, (byte) 224, 1, 27, 77, 0},
                java.util.Arrays.copyOf(job, 13));
        StringBuilder expected = new StringBuilder("\033a\001");
        text.lines().forEach(line -> {
            if (!line.isEmpty()) expected.append(String.format("%-40s", line));
            expected.append('\n');
        });
        org.junit.jupiter.api.Assertions.assertTrue(data.contains(expected.toString()),
                "Expected centered 40-column rows matching the preview");
    }

    @Test void statementWrapsOverflowWithoutLosingTheLastColumnOrIndentingTheRemainder() {
        String full = "1".repeat(40);
        assertRollLayout(ReceiptPaper.statementJob(full + "End\r\n\r\nNext"), full + "\nEnd\n\nNext");
    }
}

package ui.screens;

import services.LanApiClient.DrawerCountEvent;
import services.BalanceSheetService.DrawerHistoryOption;
import services.BalanceSheetService.SheetLine;

import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;

import static services.OverseasCashService.COUNT_DENOMINATIONS;

record DrawerHistory(DrawerHistoryOption session, List<DrawerCountEvent> events, ZoneId zone) {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm:ss a", Locale.US);
    static final String EMPTY = "—";

    static DrawerHistoryOption resolveLegacyRow(List<SheetLine> rows, int row, List<DrawerHistoryOption> options) {
        if (options == null || options.isEmpty()) return null;
        var selected = rows.get(row);
        var matches = options.stream().filter(option -> option.amount() != null
                && option.amount().compareTo(selected.amount()) == 0).toList();
        // Legacy sheets and history options are both returned in closing order.
        int occurrence = 0, count = 0;
        for (int i = 0; i < rows.size(); i++) {
            var line = rows.get(i);
            if (selected.label().equals(line.label()) && selected.amount().compareTo(line.amount()) == 0) {
                if (i < row) occurrence++;
                count++;
            }
        }
        return count == matches.size() ? matches.get(occurrence) : null;
    }

    String drawer() {
        String label = session.label();
        int end = label.lastIndexOf(" CIH");
        return end < 0 ? label : label.substring(0, end);
    }

    int closingIndex() {
        for (int i = events.size() - 1; i >= 0; i--)
            if ("CLOSE".equals(events.get(i).eventType())) return i;
        return -1;
    }

    String when(DrawerCountEvent event, boolean date) {
        if (event.createdAt() == null) return EMPTY;
        try {
            return (date ? DATE : TIME).format(Instant.parse(event.createdAt()).atZone(zone));
        } catch (DateTimeParseException ex) {
            return date ? event.createdAt() : EMPTY;
        }
    }

    static String action(DrawerCountEvent event) {
        return switch (event.eventType()) {
            case "OPEN" -> "Draw opened";
            case "CLOSE" -> "Draw closed";
            case "COUNT_EDIT" -> "Count edited";
            case "CLEAR" -> "Register count cleared";
            case "FLOAT_CALCULATED" -> "Float calculated";
            case "CORRECTION" -> "Count corrected";
            case "HANDOVER" -> switch (Objects.toString(event.reason(), "")) {
                case "AWAITING_TAKEOVER" -> "Handover submitted";
                case "TAKEOVER_ACCEPTED" -> "Handover accepted";
                default -> "Cash taken over";
            };
            default -> event.eventType().replace('_', ' ');
        };
    }

    static String cashier(DrawerCountEvent event) {
        return event.changedByName() == null || event.changedByName().isBlank() ? "Unknown cashier" : event.changedByName();
    }

    static String amount(BigDecimal value) { return value == null ? EMPTY : BalanceSheet.money(value); }

    static BigDecimal overseasTotal(DrawerCountEvent event) {
        if (event.overseasCounted() != null) return event.overseasCounted();
        var notes = event.overseasDenominationCounts();
        if (notes == null || notes.isEmpty()) return null;
        long sum = 0;
        for (int note : COUNT_DENOMINATIONS) {
            Integer qty = notes.get(String.valueOf(note));
            if (qty != null) sum += (long) note * qty;
        }
        return BigDecimal.valueOf(sum);
    }

    static String[] columns(boolean overseas) {
        return overseas ? new String[]{"Note", "Qty", "Amount"} : new String[]{"Note", "Counted", "Float", "Removed"};
    }

    static List<String[]> rows(DrawerCountEvent event, boolean overseas) {
        var counts = overseas ? event.overseasDenominationCounts() : event.denominationCounts();
        if (counts == null || counts.isEmpty()) return List.of();
        List<String[]> rows = new ArrayList<>();
        var floats = event.floatCounts();
        boolean split = floats != null && !floats.isEmpty() && event.complete();
        for (int note : COUNT_DENOMINATIONS) {
            String key = String.valueOf(note);
            Integer qty = counts.get(key);
            String bill = amount(BigDecimal.valueOf(note));
            String quantity = Objects.toString(qty, EMPTY);
            if (overseas) {
                rows.add(new String[]{bill, quantity, qty == null ? EMPTY : amount(BigDecimal.valueOf((long) note * qty))});
            } else {
                int keep = split ? floats.getOrDefault(key, 0) : 0;
                rows.add(new String[]{bill, quantity, split ? String.valueOf(keep) : EMPTY,
                        split && qty != null && qty >= keep ? String.valueOf(qty - keep) : EMPTY});
            }
        }
        rows.add(overseas ? new String[]{"TOTAL", "", amount(overseasTotal(event))}
                : new String[]{"TOTAL", amount(event.countedCash()), split ? amount(event.floatTotal()) : EMPTY,
                    split ? amount(event.cashInHand()) : EMPTY});
        return rows;
    }

    String details(int index) {
        var event = events.get(index);
        List<String> lines = new ArrayList<>();
        if (index > 0) {
            var previous = events.get(index - 1);
            changes(lines, "Register", previous.denominationCounts(), event.denominationCounts());
            changes(lines, "Overseas", previous.overseasDenominationCounts(), event.overseasDenominationCounts());
        }
        String reason = event.reason();
        if (reason != null && !reason.isBlank() && !Set.of("AWAITING_TAKEOVER", "TAKEOVER_ACCEPTED").contains(reason))
            lines.add("Reason — " + reason);
        if (event.overseasReason() != null && !event.overseasReason().isBlank())
            lines.add("Overseas reason — " + event.overseasReason());
        return String.join("\n", lines);
    }

    private static void changes(List<String> lines, String title, Map<String,Integer> before, Map<String,Integer> after) {
        if (before == null || before.isEmpty() || after == null || after.isEmpty()) return;
        List<String> changes = new ArrayList<>();
        for (int note : COUNT_DENOMINATIONS) {
            String key = String.valueOf(note);
            if (!Objects.equals(before.get(key), after.get(key))) changes.add(amount(BigDecimal.valueOf(note)) + " "
                    + Objects.toString(before.get(key), "blank") + " → " + Objects.toString(after.get(key), "blank"));
        }
        lines.add(title + (changes.isEmpty() ? " quantities unchanged" : " changes — " + String.join(", ", changes)));
    }

    String printHtml() {
        StringBuilder html = new StringBuilder("<html><body style='font-family:sans-serif;font-size:10pt'>");
        html.append("<h2>Drawer History · ").append(escape(drawer())).append(" · #").append(session.sessionId())
                .append("</h2>").append(escape(zone.getId()));
        if (session.inferred()) html.append(" · Legacy balance sheet: session match inferred");
        for (int i = 0; i < events.size(); i++) {
            var e = events.get(i);
            html.append("<hr><b>#").append(e.revision()).append(" · ").append(escape(action(e))).append(" · ")
                    .append(escape(when(e,true))).append(" ").append(when(e,false)).append("</b><br>")
                    .append(escape(cashier(e))).append(" · ").append(escape(e.deviceName())).append("<br>")
                    .append(escape(details(i)).replace("\n","<br>"));
            for (boolean overseas : new boolean[]{false, true}) {
                BigDecimal count = overseas ? overseasTotal(e) : e.countedCash();
                BigDecimal expected = overseas ? e.overseasExpected() : e.expectedCash();
                if (overseas && count == null && expected == null) continue;
                html.append("<br><b>").append(overseas ? "Overseas cash" : "Register cash")
                        .append("</b> · Expected ").append(amount(expected)).append(" · Counted ").append(amount(count));
                if (count != null && expected != null) html.append(" · Variance ").append(amount(count.subtract(expected)));
                var rows = rows(e, overseas);
                if (rows.isEmpty()) { html.append("<br>Note breakdown not recorded"); continue; }
                html.append("<table width='100%' cellspacing='0'><tr bgcolor='#eee5f5'>");
                for (String header : columns(overseas)) html.append("<th>").append(header).append("</th>");
                html.append("</tr>");
                for (String[] row : rows) {
                    html.append("<tr>");
                    for (String cell : row) html.append("<td align='center'>").append(cell).append("</td>");
                    html.append("</tr>");
                }
                html.append("</table>");
            }
        }
        return html.append("</body></html>").toString();
    }

    private static String escape(String value) {
        return Objects.toString(value, EMPTY).replace("&","&amp;").replace("<","&lt;").replace(">","&gt;");
    }
}

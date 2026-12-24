package ui.screens;

import services.LanApiClient.TvAd;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.font.FontRenderContext;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Measures the actual glyphs. All sizes here are in the poster's logical coordinate system. */
final class DeckersTvType {
    static final Font DISPLAY = load("DMSans").deriveFont(Font.BOLD);
    static final Font BODY = DISPLAY.deriveFont(Font.PLAIN);
    private static final Font FALLBACK = new Font(Font.SANS_SERIF, Font.BOLD, 1);

    private DeckersTvType() {}

    private static Font load(String name) {
        try (var input = DeckersTvType.class.getResourceAsStream("/storefront-web/fonts/" + name + ".ttf")) {
            if (input != null) return Font.createFont(Font.TRUETYPE_FONT, input);
        } catch (Exception missing) {
            // A custom installation can omit the web fonts.
        }
        return new Font(Font.SANS_SERIF, Font.PLAIN, 1);
    }

    static String clean(String value) {
        return value == null ? "" : value.strip().replaceAll("[\\s\\p{Cntrl}]+", " ");
    }

    static String detail(TvAd item) {
        String name = " " + clean(item.name()).toLowerCase(Locale.ROOT) + " ";
        return Stream.of(item.size(), item.color(), item.flavor()).map(DeckersTvType::clean)
                .filter(s -> !s.isEmpty() && !name.contains(" " + s.toLowerCase(Locale.ROOT) + " "))
                .distinct().collect(Collectors.joining("   /   "));
    }

    static Font face(Font base, String text, double size, float tracking) {
        Font supported = base.canDisplayUpTo(text) < 0 ? base : FALLBACK;
        return supported.deriveFont((float) size).deriveFont(Map.of(TextAttribute.TRACKING, tracking,
                TextAttribute.KERNING, TextAttribute.KERNING_ON));
    }

    static double line(Graphics2D g, String text, Font font, double size, float tracking, Color ink,
                       double x, double centerY, double maxWidth, boolean centered) {
        if (text.isBlank() || maxWidth <= 0) return 0;
        var context = g.getFontRenderContext();
        TextLayout layout = new TextLayout(text, face(font, text, size, tracking), context);
        var bounds = layout.getBounds();
        double scale = Math.min(1, maxWidth / Math.max(1, bounds.getWidth()));
        Graphics2D copy = (Graphics2D)g.create();
        try {
            copy.translate(x + (centered ? (maxWidth - scale * bounds.getWidth()) / 2 : 0), centerY);
            copy.scale(scale, scale);
            copy.setColor(ink);
            layout.draw(copy, (float) -bounds.getX(), (float) -bounds.getCenterY());
        } finally {
            copy.dispose();
        }
        return bounds.getWidth() * scale;
    }

    record Lines(List<TextLayout> rows, double step, double height, boolean splitWord) {
        void paint(Graphics2D g, Color ink, double x, double y, double width, boolean center) {
            g.setColor(ink);
            double baseline = y - rows.get(0).getBounds().getY();
            for (var row : rows) {
                var bounds = row.getBounds();
                double shift = center ? (width - bounds.getWidth()) / 2 : 0;
                row.draw(g, (float) (x + shift - bounds.getX()), (float) baseline);
                baseline += step;
            }
        }
    }

    static Lines headline(Graphics2D g, String text, double width, double height, double maxSize) {
        text = clean(text);
        if (text.isEmpty()) text = "Deckers";
        // Bound pathological catalog entries and retain whole Unicode code points.
        if (text.codePointCount(0, text.length()) > 240) text = text.substring(0, text.offsetByCodePoints(0, 239)) + "…";
        var context = g.getFontRenderContext();
        double low = 8, high = maxSize;
        Lines best = measure(context, text, width, low);
        for (int i = 0; i < 10; i++) {
            double size = i == 0 ? high : (low + high) / 2;
            Lines attempt = measure(context, text, width, size);
            if (!attempt.splitWord() && attempt.height() <= height
                    && attempt.rows().stream().allMatch(l -> l.getBounds().getWidth() <= width)) {
                best = attempt;
                if (i == 0) break;
                low = size;
            } else high = size;
        }
        return best;
    }

    private static Lines measure(FontRenderContext context, String text, double width, double size) {
        AttributedString attributed = new AttributedString(text);
        attributed.addAttribute(TextAttribute.FONT, face(DISPLAY, text, size, -.032f));
        var breaker = new LineBreakMeasurer(attributed.getIterator(), context);
        var lines = new ArrayList<TextLayout>();
        boolean splitWord = false;
        while (breaker.getPosition() < text.length()) {
            TextLayout line = breaker.nextLayout((float) width, text.length(), true);
            if (line == null) {
                int start = breaker.getPosition();
                int end = text.indexOf(' ', start);
                if ((end < 0 ? text.length() : end) - start <= 22) splitWord = true;
                line = breaker.nextLayout((float) width);
            }
            lines.add(line);
        }
        double step = size * 1.065;
        for (int i = 1; i < lines.size(); i++) {
            var prev = lines.get(i - 1).getBounds();
            var next = lines.get(i).getBounds();
            step = Math.max(step, prev.getMaxY() - next.getY() + size * .055);
        }
        double height = (lines.size() - 1) * step - lines.get(0).getBounds().getY()
                + lines.get(lines.size() - 1).getBounds().getMaxY();
        return new Lines(lines, step, height, splitWord);
    }
}

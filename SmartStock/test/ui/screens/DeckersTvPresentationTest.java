package ui.screens;

import org.junit.jupiter.api.Test;
import services.DeckersTvStyle;
import services.DeckersTvStyle.Design;
import services.DeckersTvStyle.Pace;
import services.DeckersTvStyle.Transition;
import services.LanApiClient.TvAd;
import ui.screens.DeckersTvPoster.Frame;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class DeckersTvPresentationTest {
    private static TvAd item(int i) {
        return new TvAd(i, "Watercolour pencils " + i, "24 pack", "Assorted", null,
                BigDecimal.valueOf(1250), "sample-" + i);
    }

    private static BufferedImage color(int w, int h, Color color) {
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try { g.setColor(color); g.fillRect(0, 0, w, h); } finally { g.dispose(); }
        return image;
    }

    @Test void studioMixVisitsEveryDesignAndEffectWithoutConsecutiveRepeats() {
        var style = DeckersTvStyle.DEFAULT;
        for (int i = 0; i < 256; i++) {
            assertNotEquals(style.lookAt(i), style.lookAt(i + 1));
            assertNotEquals(style.effectAt(i), style.effectAt(i + 1));
            if (i % 6 == 0) assertEquals(6, IntStream.range(i, i+6).mapToObj(style::lookAt).distinct().count());
            if (i % 8 == 0) assertEquals(8, IntStream.range(i, i+8).mapToObj(style::effectAt).distinct().count());
        }
        var fixed = new DeckersTvStyle(Design.POP, Transition.IRIS, Pace.GENTLE, false, false, "");
        assertEquals(Design.POP, fixed.lookAt(400));
        assertEquals(Transition.IRIS, fixed.effectAt(1234));
    }

    @Test void shufflePreloadsTheNextItemAndCompletesPassesWithoutBoundaryDuplicates() {
        var sequence = new DeckersTvSequence(new Random(352));
        for (int n : List.of(2, 3, 11, 200)) {
            var items = IntStream.range(0, n).mapToObj(DeckersTvPresentationTest::item).toList();
            sequence.reset(items, true, items.get(n-1));
            assertEquals(items.get(n-1), sequence.current());
            for (int pass = 0; pass < 12; pass++) {
                var seen = new HashSet<TvAd>();
                for (int i = 0; i < n; i++) {
                    var current = sequence.current();
                    assertTrue(seen.add(current));
                    TvAd peek = sequence.peek();
                    assertNotEquals(current, peek);
                    assertEquals(peek, sequence.peek());
                    assertEquals(peek, sequence.next());
                }
                assertEquals(new HashSet<>(items), seen);
            }
        }
        sequence.reset(List.of(), true, null);
        assertNull(sequence.next());
        sequence.reset(List.of(item(1)), true, null);
        assertEquals(item(1), sequence.next());
        sequence.reset(List.of(item(1), item(2)), false, item(2));
        assertEquals(item(2), sequence.current());
        assertEquals(item(1), sequence.next());
        assertEquals(item(2), sequence.previous());
    }

    @Test void transitionFramesHaveCompleteCoverageAndStopAtTheDestination() {
        int w = 219, h = 127;
        var old = new Frame(color(w,h,Color.RED), null, 0, 0);
        var next = new Frame(color(w,h,Color.BLUE), null, 0, 0);
        for (var effect : Transition.values()) {
            var style = new DeckersTvStyle(null, effect, Pace.SMOOTH, false, false, "");
            int duration = DeckersTvMotion.duration(style, next);
            if (effect == Transition.OFF) assertEquals(0, duration);
            else assertEquals(Pace.SMOOTH.millis(), duration);
            for (int step = 0; step <= 10; step++) for (int cue : new int[]{0,1}) {
                BufferedImage canvas = color(w,h,Color.GREEN);
                var g = canvas.createGraphics();
                try { DeckersTvMotion.paint(g, w, h, old, next, style, cue, duration * step/10); }
                finally { g.dispose(); }
                int changed = 0;
                for (int y=0; y<h; y++) for (int x=0; x<w; x++) {
                    int pixel = canvas.getRGB(x,y);
                    if (pixel == Color.GREEN.getRGB()) fail("Gap in " + effect + " at " + step);
                    if (pixel != Color.RED.getRGB()) changed++;
                    if ((step == 10 || duration == 0) && pixel != Color.BLUE.getRGB()) fail("Final frame " + effect);
                }
                if (duration > 0 && step == 0) assertEquals(0, changed);
                if (duration > 0 && step == 5) assertTrue(changed > 0, effect.toString());
            }
        }
    }

    @Test void approvedArtworkIgnoresDesignAndCopyAtEveryAspect() {
        var art = color(100, 125, Color.BLUE);
        var ad = new TvAd(99, "This name must not appear", "A4", "", "", BigDecimal.ONE, "ad", "ad_portrait");
        for (var design : Design.values()) {
            var style = new DeckersTvStyle(design, Transition.GLIDE, Pace.GENTLE, true, false, "Caption");
            for (var d : List.of(new Dimension(400,225), new Dimension(225,400), new Dimension(400,400))) {
                var frame = DeckersTvPoster.prepare(d.width, d.height, ad, art, style, 0, "", true);
                assertNull(frame.hero());
                assertEquals(Color.BLUE.getRGB(), frame.base().getRGB(d.width/2,d.height/2));
                assertEquals(Color.BLACK.getRGB(), frame.base().getRGB(0,0));
                int[] pixels = frame.base().getRGB(0,0,d.width,d.height,null,0,d.width);
                for (int pixel : pixels)
                    if (pixel != Color.BLUE.getRGB() && pixel != Color.BLACK.getRGB()) fail("Artwork changed");
            }
        }
    }

    @Test void layoutsKeepLongNamesAndOptionalPriceOnTheCanvas() {
        var image = color(300, 400, Color.GREEN);
        var ad = new TvAd(11, "Artist-grade coloured pencils and watercolour brushes in a presentation case",
                "A4", "Blue", null, BigDecimal.valueOf(1234567), null);
        for (var design : Design.values()) for (var size : List.of(new Dimension(480,270), new Dimension(270,480),
                new Dimension(320,320), new Dimension(256,320))) {
            var style = new DeckersTvStyle(design, Transition.LIFT, Pace.GENTLE, false, false, "Shop in store");
            var frame = DeckersTvPoster.prepare(size.width, size.height, ad, image, style, 1, "", true);
            assertNotNull(frame.hero());
            assertTrue(DeckersTvMotion.duration(style, frame) > style.pace().millis());
            var other = new DeckersTvStyle(design, null, null, false, true, style.caption());
            var hidden = DeckersTvPoster.render(size.width, size.height, ad, image, other, 1, "");
            var visible = DeckersTvPoster.render(size.width, size.height, ad, image, style, 1, "");
            int changes = 0;
            for (int y = size.height/2; y < size.height; y++)
                for (int x = 0; x < size.width; x++) if (visible.getRGB(x,y) != hidden.getRGB(x,y)) changes++;
            assertTrue(changes > 100, design + " " + size);
        }
    }

    @Test void staleImagesCannotOverwriteNewerProductsOrBlockTheTillThread() throws Exception {
        var fetching = new CountDownLatch(1);
        var unblock = new CountDownLatch(1);
        var ready = new CountDownLatch(1);
        var slowFinished = new CountDownLatch(1);
        var onTill = new AtomicBoolean();
        var shown = new AtomicReference<TvAd>();
        var slide = new DeckersTvSlide((ad, output) -> {
            if (SwingUtilities.isEventDispatchThread()) onTill.set(true);
            if (ad.productId() == 1) {
                fetching.countDown();
                try { unblock.await(5,TimeUnit.SECONDS); }
                catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                slowFinished.countDown();
            }
            return color(60,60,Color.BLUE);
        });
        try {
            SwingUtilities.invokeAndWait(() -> {
                slide.setSize(480,270);
                slide.onReady(ok -> { shown.set(slide.displayed()); ready.countDown(); });
                slide.showAd(item(1), "Output");
            });
            assertTrue(fetching.await(5,TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(() -> slide.showAd(item(2), "Output", DeckersTvStyle.DEFAULT, 8, false));
            assertTrue(ready.await(8,TimeUnit.SECONDS));
            assertFalse(onTill.get());
            assertEquals(item(2), shown.get());
            unblock.countDown();
            assertTrue(slowFinished.await(5,TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(item(2), slide.displayed());
                assertEquals(8, slide.cue());
                assertTrue(slide.hasPhoto());
            });
        } finally {
            unblock.countDown();
            SwingUtilities.invokeAndWait(slide::clear);
        }
    }
}

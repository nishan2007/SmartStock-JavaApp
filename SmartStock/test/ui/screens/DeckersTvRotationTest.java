package ui.screens;

import org.junit.jupiter.api.Test;
import services.DeckersTvStyle;
import services.LanApiClient.TvAd;
import services.LanApiClient.TvPlayback;

import javax.swing.*;
import java.awt.image.BufferedImage;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class DeckersTvRotationTest {
    private static TvAd ad(int id) {
        return new TvAd(id, "Book " + id, "", "", "", BigDecimal.valueOf(id * 100), "image-" + id);
    }

    private static TvAd art(int id) {
        return new TvAd(id, "Book " + id, "", "", "", BigDecimal.TEN, "art-" + id, "ad_landscape");
    }

    private static void until(BooleanSupplier condition) throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        var timer = new Timer(15, e -> { if (condition.getAsBoolean()) ready.countDown(); });
        try {
            SwingUtilities.invokeAndWait(timer::start);
            assertTrue(ready.await(8, TimeUnit.SECONDS), "The frame did not reach the requested state");
        } finally { SwingUtilities.invokeAndWait(timer::stop); }
    }

    @Test void independentOutputsDropSoldOutOrRepricedSlidesEvenWhileDownloading() throws Exception {
        var photo = new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB);
        var release = new CountDownLatch(1);
        var slideA = new DeckersTvSlide((ad, output) -> {
            if (ad.productId() == 2) {
                try { release.await(10, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            return photo;
        });
        var slideB = new DeckersTvSlide((ad, output) -> photo);
        var left = new DeckersTvRotation(slideA, "2");
        var right = new DeckersTvRotation(slideB, "3");
        var reprice = new TvAd(1, "Book 1", "", "", "", BigDecimal.valueOf(150), "image-1");
        try {
            SwingUtilities.invokeAndWait(() -> {
                slideA.setSize(480,270);
                slideB.setSize(270,480);
                left.apply(new TvPlayback(30,List.of(ad(1),ad(2))));
                right.apply(new TvPlayback(40,List.of(ad(1),ad(2))));
            });
            until(() -> left.scheduledMillis() == 30000 && right.scheduledMillis() == 40000);
            SwingUtilities.invokeAndWait(() -> {
                left.advance();
                assertEquals(ad(1), slideA.displayed());
                assertEquals(0, left.scheduledMillis());
                left.apply(new TvPlayback(20, List.of(ad(2))));
                assertNull(slideA.displayed(), "The sold-out ad must disappear during the download");
                assertEquals(0, left.scheduledMillis());
                assertEquals(ad(1), slideB.displayed());
                right.apply(new TvPlayback(40, List.of(reprice,ad(2))));
                assertNull(slideB.displayed(), "Do not continue to show the old price");
            });
            release.countDown();
            until(() -> left.scheduledMillis() == 20000 && right.scheduledMillis() == 40000);
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(ad(2), slideA.displayed());
                assertEquals(reprice, slideB.displayed());
                right.apply(new TvPlayback(7, List.of(), 3, true, null));
                assertNull(slideB.displayed());
                assertEquals(0, right.scheduledMillis());
                assertEquals(ad(2), slideA.displayed());
                right.apply(new TvPlayback(7, List.of(reprice), 3));
            });
            until(() -> reprice.equals(slideB.displayed()) && right.scheduledMillis() == 7000);
            SwingUtilities.invokeAndWait(() -> {
                int prior = slideB.cue();
                right.advance();
                assertEquals(reprice, slideB.displayed());
                assertEquals(0, right.scheduledMillis());
                assertEquals(prior, slideB.cue());
            });
            until(() -> slideB.cue() == 1);
        } finally {
            release.countDown();
            SwingUtilities.invokeAndWait(() -> { left.stop(); right.stop(); });
        }
    }

    @Test void failedApprovedArtworkIsSkippedAndAllMissingUsesBoundedRetries() throws Exception {
        var photo = new BufferedImage(80,45,BufferedImage.TYPE_INT_RGB);
        var slide = new DeckersTvSlide((ad,key) -> ad.productId() == 2 ? photo : null);
        var player = new DeckersTvRotation(slide, "3");
        try {
            SwingUtilities.invokeAndWait(() -> {
                slide.setSize(360,200);
                player.apply(new TvPlayback(16, List.of(art(1),art(2))));
            });
            until(() -> art(2).equals(slide.displayed()));
            SwingUtilities.invokeAndWait(() -> {
                player.apply(new TvPlayback(3, List.of(art(3),art(4))));
                assertNull(slide.displayed());
            });
            until(() -> player.scheduledMillis() == 10000);
            SwingUtilities.invokeAndWait(() -> {
                assertNull(slide.displayed());
                player.apply(new TvPlayback(12, List.of(art(2))));
            });
            until(() -> art(2).equals(slide.displayed()));
            SwingUtilities.invokeAndWait(() -> assertEquals(0, player.scheduledMillis()));
        } finally { SwingUtilities.invokeAndWait(player::stop); }
    }

    @Test void oneProductWithMotionDisabledDoesNotFlashOrKeepRotating() throws Exception {
        var style = new DeckersTvStyle(null, DeckersTvStyle.Transition.OFF, null, false, false, "");
        var slide = new DeckersTvSlide((ad, key) -> new BufferedImage(90,90,BufferedImage.TYPE_INT_RGB));
        var player = new DeckersTvRotation(slide, "3");
        try {
            SwingUtilities.invokeAndWait(() -> {
                slide.setSize(360,200);
                player.apply(new TvPlayback(6, List.of(ad(1)), 1, true, style));
            });
            until(() -> ad(1).equals(slide.displayed()));
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(0, player.scheduledMillis());
                assertEquals(0, slide.motionMillis());
            });
        } finally { SwingUtilities.invokeAndWait(player::stop); }
    }

    @Test void removingASlideDuringAnAnimationCancelsTheEffectAndTheNextTimer() throws Exception {
        var host = new JPanel(null);
        var slide = new DeckersTvSlide((ad, key) -> new BufferedImage(160,90,BufferedImage.TYPE_INT_RGB));
        var player = new DeckersTvRotation(slide, "2");
        var style = new DeckersTvStyle(null, DeckersTvStyle.Transition.IRIS,
                DeckersTvStyle.Pace.GENTLE, false, false, "");
        try {
            SwingUtilities.invokeAndWait(() -> {
                host.setSize(480,270);
                host.add(slide);
                slide.setSize(host.getSize());
                host.addNotify();
                player.apply(new TvPlayback(30, List.of(ad(1),ad(2)), 1, true, style));
            });
            until(() -> ad(1).equals(slide.displayed()));
            SwingUtilities.invokeAndWait(player::advance);
            until(() -> ad(2).equals(slide.displayed()) && slide.motionMillis() > 0);
            SwingUtilities.invokeAndWait(() -> {
                assertTrue(player.scheduledMillis() > 30000);
                player.apply(new TvPlayback(30, List.of(), 1, true, style));
                assertNull(slide.displayed());
                assertEquals(0, slide.motionMillis());
                assertEquals(0, player.scheduledMillis());
            });
            SwingUtilities.invokeAndWait(() -> assertNull(slide.displayed()));
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                player.stop();
                host.removeNotify();
            });
        }
    }
}

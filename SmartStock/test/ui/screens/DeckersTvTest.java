package ui.screens;

import org.junit.jupiter.api.Test;
import services.LanApiClient.CatalogProduct;
import services.LanApiClient.TvAd;
import services.LanApiClient.TvNow;
import services.LanApiClient.TvScreen;
import services.LanApiClient.TvState;
import ui.design.DeckersPalette;

import javax.swing.SwingUtilities;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DeckersTvTest {
    private CatalogProduct item(int id, int quantity, int price, String type) {
        return new CatalogProduct(id, "Notebook", "A4", "Internal notes", "SKU" + id,
                BigDecimal.valueOf(price), type, 1, quantity, "Brand", "", "", null,
                "Blue", null, null, null);
    }

    @Test void mainScreenUsesItsOwnAssignmentAndNeverInheritsDedicatedOrExtendedPlaylists() {
        assertEquals("Main screen", DeckersTvPlayer.primaryOutput(DeckersTvPlayer.Mode.NORMAL));
        assertEquals("Dedicated TV", DeckersTvPlayer.primaryOutput(DeckersTvPlayer.Mode.DEDICATED));
        assertNull(DeckersTvPlayer.primaryOutput(DeckersTvPlayer.Mode.EXTENDED_ONLY));
    }

    @Test void approvedArtIsFittedWithoutCroppingOrPriceOverlays() {
        var art = new BufferedImage(160, 90, BufferedImage.TYPE_INT_RGB);
        art.setRGB(0, 0, java.awt.Color.RED.getRGB());
        art.setRGB(159, 89, java.awt.Color.BLUE.getRGB());
        var target = new BufferedImage(320, 200, BufferedImage.TYPE_INT_RGB);
        var g = target.createGraphics();
        try { DeckersTvSlide.paintArtwork(g, art, 320, 200); } finally { g.dispose(); }
        assertEquals(java.awt.Color.RED.getRGB(), target.getRGB(0, 10));
        assertEquals(java.awt.Color.BLUE.getRGB(), target.getRGB(319, 189));
        assertEquals(java.awt.Color.BLACK.getRGB(), target.getRGB(0, 9));
    }

    @Test void approvedArtworkFollowsScreenOrientation() {
        assertEquals("ad_landscape", DeckersTvPlayer.format(new Rectangle(1920,1080)));
        assertEquals("ad_story", DeckersTvPlayer.format(new Rectangle(1080,1920)));
        assertEquals("ad_portrait", DeckersTvPlayer.format(new Rectangle(1080,1350)));
        assertEquals("ad_square", DeckersTvPlayer.format(new Rectangle(1080,1080)));
    }

    @Test void onlySeparateScreensIncludingLeftHandTvAreAllowed() {
        var main = new Rectangle(0, 0, 1920, 1080);
        var till = new Rectangle(1920, 0, 1280, 720);
        var left = new Rectangle(-1920, 0, 1920, 1080);
        var screens = Map.of("1", main, "2", till, "3", left);
        assertEquals(Map.of("3", left), DeckersTvPlayer.extendedOutputs(screens, main, List.of(till)));
        assertEquals(Map.of("2", till), DeckersTvPlayer.extendedOutputs(screens, main, List.of(left)));
        assertEquals(Set.of("2","3"), DeckersTvPlayer.extendedOutputs(screens, main, List.of(main)).keySet());
    }

    @Test void disconnectAndPrimaryReassignmentNeverRedirectAdvertisingToTheTill() {
        var main = new Rectangle(0, 0, 1920, 1080);
        var tv = new Rectangle(1920, 0, 1920, 1080);
        assertTrue(DeckersTvPlayer.extendedOutputs(Map.of("1",main), main, List.of()).isEmpty());
        assertTrue(DeckersTvPlayer.extendedOutputs(Map.of("3",main), main, List.of()).isEmpty());
        assertTrue(DeckersTvPlayer.extendedOutputs(Map.of("1",main,"3",tv), tv, List.of(main)).isEmpty());
        assertTrue(DeckersTvPlayer.extendedOutputs(Map.of("2",tv,"3",tv), main, List.of()).isEmpty());
        assertTrue(DeckersTvPlayer.extendedOutputs(Map.of("2",new Rectangle(1500,0,900,700)),main,List.of()).isEmpty());
    }

    @Test void rotationUsesCurrentPricesAndSelectionOrderAndSkipsUnavailableItems() {
        var first = item(1, 3, 200, "INVENTORY");
        var last = item(5, 8, 100, "INVENTORY");
        var ids = List.of(5, 3, 4, 1, 2, 5, 6);
        assertEquals(List.of(last, first), DeckersTvPlayer.playlist(ids, List.of(first,
                item(2, 0, 100, "INVENTORY"), item(3, 3, 0, "INVENTORY"),
                item(4, 2, 100, "SERVICE"), last)));
        var changed = item(1, 1, 300, "INVENTORY");
        assertEquals(List.of(changed), DeckersTvPlayer.playlist(ids, List.of(changed)));
        assertTrue(DeckersTvPlayer.playlist(ids, List.of()).isEmpty());
    }

    @Test void liveStatusRequiresFreshPlayerConfirmation() {
        var ad = new TvAd(1, "Pen", "", "", "", BigDecimal.ONE, "");
        var now = new TvNow(TvState.PLAYING, 3, ad, false, 1, 2);
        var ids = List.of(1, 2);
        assertEquals("Live   1 / 2", DeckersTvMonitor.status(
                new TvScreen("a","pc","2","TV",ids,5,true,3,true,false,now)));
        assertEquals("Updating…", DeckersTvMonitor.status(
                new TvScreen("a","pc","2","TV",ids,5,true,4,true,false,now)));
        assertEquals("Offline", DeckersTvMonitor.status(
                new TvScreen("a","pc","2","TV",ids,5,true,3,false,false,now)));
        assertEquals("Awaiting report", DeckersTvMonitor.status(
                new TvScreen("a","pc","2","TV",ids,5,true,3,true,false,null)));
    }

    @Test void updatingRotationKeepsCurrentProductUntilRemoved() {
        var one = new TvAd(1, "One", "", "", "", BigDecimal.ONE, "");
        var two = new TvAd(2, "Two", "", "", "", BigDecimal.TEN, "");
        var changed = new TvAd(1, "One", "", "", "", BigDecimal.TEN, "");
        assertEquals(1, DeckersTvPlayer.updatedIndex(one, List.of(two, one)));
        assertEquals(1, DeckersTvPlayer.updatedIndex(one, List.of(two, changed)));
        assertEquals(0, DeckersTvPlayer.updatedIndex(one, List.of(two)));
    }

    @Test void missingImageStillRendersTitleAndPrice() throws Exception {
        var item = item(1, 2, 500, "INVENTORY");
        assertEquals("Notebook · A4 · Blue", DeckersTvSlide.title(item));
        SwingUtilities.invokeAndWait(() -> {
            var slide = new DeckersTvSlide();
            slide.showProduct(item);
            for (int width : List.of(400, 1920)) {
                int height = width * 9 / 16;
                slide.setSize(width, height);
                var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                var g = image.createGraphics();
                try { slide.paint(g); } finally { g.dispose(); }
                assertTrue(contains(image, height / 4, height * 3 / 5, java.awt.Color.WHITE.getRGB()));
                assertTrue(contains(image, height * 3 / 5, height, DeckersPalette.YELLOW.getRGB()));
            }
        });
    }

    private boolean contains(BufferedImage image, int start, int end, int color) {
        for (int y = start; y < end; y++)
            for (int x = 0; x < image.getWidth(); x++)
                if (image.getRGB(x, y) == color) return true;
        return false;
    }
}

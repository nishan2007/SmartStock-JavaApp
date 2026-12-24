package gy.deckers.studio;

import gy.deckers.studio.pdfeditor.PdfDocument;
import org.junit.jupiter.api.Test;
import publishing.Publication;
import publishing.PublicationRenderer;
import javax.swing.*;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.AbstractList;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class PublicationEditingPerformanceTest {
    @Test void repaintDoesNotReopenEveryImageOnAPhotoPage() throws Exception {
        var live = new Publication();
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        live.assets = new java.util.LinkedHashMap<>() {
            @Override public String get(Object key) {
                reads.incrementAndGet();
                return super.get(key);
            }
        };
        var canvas = new BufferedImage(90,50,BufferedImage.TYPE_INT_RGB);
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(canvas,"png",bytes);
        for (int i=0;i<5;i++) {
            var photo = new Publication.Element();
            photo.type = "IMAGE";
            photo.asset = "picture"+i;
            live.assets.put(photo.asset,java.util.Base64.getEncoder().encodeToString(bytes.toByteArray()));
            live.pages.get(0).objects.add(photo);
        }
        var renderer = new PublicationRenderer(live,2048);
        var g = canvas.createGraphics();
        try {
            renderer.pasteboard(g,0,Map.of());
            assertEquals(5,reads.get());
            renderer.pasteboard(g,0,Map.of());
            assertEquals(5,reads.get());
        } finally { g.dispose(); }
    }

    @Test void lastPagePaintAndEditNeverReadUnrelatedLayers() {
        var live = new Publication();
        while (live.pages.size() < 500) live.pages.add(new Publication.Page());
        for (var page : live.pages) page.objects.add(new Publication.Element());
        var previous = live.copy();
        var edits = new PublicationEdits();
        edits.bind(live);
        for (int i = 0; i < 499; i++) {
            live.pages.get(i).objects = new AbstractList<>() {
                public int size() { return 1; }
                public Publication.Element get(int index) { throw new AssertionError("Off-page layer read"); }
            };
        }
        var active = live.pages.get(499).objects.get(0);
        active.text = "{{page}}";
        var canvas = new BufferedImage(360,200,BufferedImage.TYPE_INT_RGB);
        var g = canvas.createGraphics();
        try {
            g.scale(4,4);
            new PublicationRenderer(live).pasteboard(g,499,Map.of());
        } finally { g.dispose(); }
        var next = edits.snapshot(live,499,previous);
        for (int i = 0; i < 499; i++) assertSame(previous.pages.get(i),next.pages.get(i));
        assertSame(next,edits.snapshot(live,499,next));
        active.text = "Later";
        assertEquals("{{page}}",next.pages.get(499).objects.get(0).text);
        assertEquals("Text",previous.pages.get(499).objects.get(0).text);
    }

    @Test void coalescedEditsKeepOtherThumbnailsAndInvalidateLinkedFollowers() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var live = new Publication();
            while (live.pages.size() < 5) live.pages.add(new Publication.Page());
            for (var page : live.pages) page.objects.add(new Publication.Element());
            var edits = new PublicationEdits();
            edits.bind(live);
            var before = live.copy();
            var strip = new PublicationPages(i -> fail("Unexpected navigation"));
            strip.useSnapshot(before,0);
            try {
                var field = PublicationPages.class.getDeclaredField("images");
                field.setAccessible(true);
                @SuppressWarnings("unchecked")
                var images = (Map<Integer,BufferedImage>)field.get(strip);
                for (int i = 0; i < 5; i++) images.put(i,new BufferedImage(2,2,1));
                live.pages.get(1).objects.get(0).x++;
                var first = edits.snapshot(live,1,before);
                live.pages.get(3).objects.get(0).story = "flow";
                var second = edits.snapshot(live,3,first);
                strip.useSnapshot(second,3);
                assertEquals(java.util.Set.of(0,2),images.keySet());
                live.pages.add(new Publication.Page());
                strip.useSnapshot(edits.snapshot(live,5,second),5);
                assertEquals(5,strip.list.getSelectedIndex());
                assertEquals(java.util.Set.of(0,2),images.keySet());
            } catch (ReflectiveOperationException ex) { throw new AssertionError(ex); }
        });
    }

    @Test void pdfOverlayKeepsOtherPageCachedAndUndoRestoresArtwork() throws Exception {
        try (var pdf = new PdfDocument()) {
            pdf.blank(0);
            pdf.blank(1);
            var first = pdf.render(0,0.5f);
            var last = pdf.render(1,0.5f);
            pdf.text(1,"Example",40,60,12,Color.BLACK);
            assertSame(first,pdf.render(0,0.5f));
            assertNotSame(last,pdf.render(1,0.5f));
            assertTrue(pdf.text(1).contains("Example"));
            pdf.undo();
            assertTrue(pdf.text(1).isBlank());
        }
    }
}

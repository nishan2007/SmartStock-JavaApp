package gy.deckers.studio;

import gy.deckers.studio.pdfeditor.PdfDocument;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import publishing.*;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class StudioLoadingTest {
    @TempDir Path folder;

    private Publication photos() throws Exception {
        var p=new Publication();
        p.pages.clear();
        for(int i=0;i<6;i++){
            var page=new Publication.Page();
            p.pages.add(page);
            var image=new BufferedImage(120,60,BufferedImage.TYPE_INT_RGB);
            var g=image.createGraphics();
            g.setColor(new Color(10+i*30,40,120));g.fillRect(0,0,120,60);g.dispose();
            PublicationImport.addImage(p,page,image,0,0,90,50);
        }
        return p;
    }

    @Test void browsingReadsOnlyRequestedArtworkAndOpeningPreservesOriginals()throws Exception{
        var p=photos();
        var path=folder.resolve("design.sspub");
        PublicationLargeFiles.write(path,p);
        var cache=folder.resolve("assets");
        var preview=PublicationLargeFiles.previewPage(path,4,cache);
        assertEquals(6,preview.pages.size());
        assertEquals(Set.of(p.pages.get(4).objects.get(0).asset),preview.assetIds());
        try(var files=Files.list(cache)){assertEquals(1,files.count());}
        var opened=PublicationLargeFiles.openVerified(path,cache);
        assertEquals(BadgeTemplateLibrary.fingerprint(path),opened.revision());
        for(String id:p.assetIds())assertArrayEquals(p.assetBytes(id),opened.document().assetBytes(id));
        Files.write(path,new byte[]{1},StandardOpenOption.APPEND);
        assertThrows(java.io.IOException.class,()->StudioDocumentSave.write(path,opened.revision(),target->fail()));
    }

    @Test void pageInsertionDraftDetachesOnlyChangedPageAndResources()throws Exception{
        var p=photos();
        var draft=BusinessCardsPanel.imageDraft(p,4);
        assertSame(p.pages.get(0),draft.pages.get(0));
        assertNotSame(p.pages.get(4),draft.pages.get(4));
        draft.pages.get(4).objects.clear();
        draft.assets.clear();
        assertEquals(1,p.pages.get(4).objects.size());
        assertEquals(6,p.assets.size());
    }

    private static <T> T edt(Callable<T> action)throws Exception{
        var result=new FutureTask<>(action);
        SwingUtilities.invokeAndWait(result);
        return result.get();
    }
    private static void await(Callable<Boolean> ready)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        while(!edt(ready)){
            if(System.nanoTime()>end)fail("Preview did not finish");
            Thread.sleep(20);
        }
    }

    @Test void rapidPageSwitchPrioritizesCurrentThenNeighboursAndReleasesOnHide()throws Exception{
        var p=photos();
        var cache=edt(()->new CanvasImages(()->{}));
        var ids=p.pages.stream().map(pg->pg.objects.get(0).asset).toList();
        try{
            edt(()->{cache.show(p,0);cache.show(p,4);return null;});
            await(()->cache.get(ids.get(4))!=null);
            await(()->cache.get(ids.get(3))!=null&&cache.get(ids.get(5))!=null);
            assertNull(edt(()->cache.get(ids.get(0))));
            assertNull(edt(()->cache.get(ids.get(2))));
        }finally{edt(()->{cache.clear();return null;});}
        assertNull(edt(()->cache.get(ids.get(4))));
    }

    @Test void cancelledPickerRequestCannotReplaceNewSelectionAndCacheChecksRevision()throws Exception{
        var file=Files.writeString(folder.resolve("item"),"first");
        var picker=new TemplatePreviews<Integer>();
        var displayed=new AtomicInteger();
        var loads=new AtomicInteger();
        Runnable request=()->picker.request(file,0,loads::incrementAndGet,displayed::set,()->displayed.set(-1));
        SwingUtilities.invokeAndWait(()->{
            picker.request(file,1,()->99,displayed::set,()->displayed.set(-1));
            request.run();
        });
        await(()->displayed.get()==1);
        displayed.set(0);SwingUtilities.invokeAndWait(request);
        await(()->displayed.get()!=0);
        assertEquals(1,displayed.get());
        Files.writeString(file,"another revision");
        SwingUtilities.invokeAndWait(request);
        await(()->displayed.get()==2);
    }

    @Test void overlayPreviewMatchesExportAcrossRotationUndoAndRedo()throws Exception{
        try(var pdf=new PdfDocument()){
            pdf.blank(0);pdf.blank(1);
            pdf.text(1,"Text overlay",30,90,18,Color.BLACK);
            pdf.rotate(new int[]{1},90);
            pdf.text(1,"After rotation",45,160,24,Color.BLUE);
            pdf.undo();pdf.undo();pdf.redo();pdf.redo();
            var preview=pdf.render(1,1);
            try(var saved=PDDocument.load(pdf.bytes())){
                var output=new PDFRenderer(saved).renderImage(1,1);
                assertEquals(output.getWidth(),preview.getWidth());
                assertEquals(output.getHeight(),preview.getHeight());
                int w=output.getWidth(),h=output.getHeight();
                assertArrayEquals(output.getRGB(0,0,w,h,null,0,w),preview.getRGB(0,0,w,h,null,0,w));
            }
            pdf.undo();
            assertEquals(List.of("Text overlay"),pdf.objects(1).stream().map(PdfDocument.Overlay::text).toList());
            // PDFBox can split rotated text across several lines.
            String extracted=pdf.text(1).replaceAll("\\s+","");
            assertEquals("Textoverlay",extracted);
        }
    }
}

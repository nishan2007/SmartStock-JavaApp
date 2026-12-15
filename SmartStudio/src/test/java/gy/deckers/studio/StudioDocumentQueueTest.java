package gy.deckers.studio;

import com.google.gson.*;
import org.apache.pdfbox.pdmodel.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import publishing.PublicationLargeFiles;
import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.print.*;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.List;
import static gy.deckers.studio.DocumentQueueFiles.*;
import static org.junit.jupiter.api.Assertions.*;

class StudioDocumentQueueTest {
    @TempDir Path root;
    private static final long NOW=Instant.parse("2026-12-11T13:30:00Z").toEpochMilli();
    private static final Clock CLOCK=Clock.fixed(Instant.ofEpochMilli(NOW),ZoneOffset.UTC);
    private static final Gson JSON=new Gson();
    private static JsonObject json(Object...fields){
        var o=new JsonObject();for(int i=0;i<fields.length;i+=2)o.add(fields[i].toString(),JSON.toJsonTree(fields[i+1]));return o;
    }
    private static Item file(String name,byte[] bytes)throws Exception{
        return new Item(UUID.randomUUID(),0,name,bytes.length,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),false,NOW+10000);
    }
    private Local download(String name,byte[] bytes)throws Exception{
        return new DocumentQueueFiles(root,CLOCK,req->{
            int offset=req.get("offset").getAsInt();
            byte[] part=Arrays.copyOfRange(bytes,offset,Math.min(offset+CHUNK,bytes.length));
            return json("bytes",Base64.getEncoder().encodeToString(part),"offset",offset);
        }).fetch(file(name,bytes),s->{});
    }
    @Test void authenticatedChunksAreVerifiedAndExpire()throws Exception{
        byte[] bytes=new byte[CHUNK+4];bytes[CHUNK+2]=127;
        var local=download("archive.zip",bytes);
        assertArrayEquals(bytes,Files.readAllBytes(local.path()));
        var later=new DocumentQueueFiles(root,Clock.offset(CLOCK,Duration.ofSeconds(10)),r->{throw new AssertionError();});
        later.cleanup(false);
        assertFalse(Files.exists(local.path()));
        assertThrows(IOException.class,()->later.fetch(local.item(),s->{}));
        var corrupt=new DocumentQueueFiles(root,CLOCK,r->json("bytes","AQID","offset",0));
        assertThrows(IOException.class,()->corrupt.fetch(file("test.jpg",new byte[3]),s->{}));
        assertThrows(IllegalArgumentException.class,()->file("../sample.pdf",new byte[2]));
        try(var items=Files.list(root)){assertEquals(0,items.count());}
    }
    @Test void savingBatchesNeverOverwritesPreviousCopies()throws Exception{
        byte[] original={1,2,3},next={4,5,6};
        Path output=Files.createDirectory(root.resolve("saved"));
        Local first=download("IMG_0001.jpg",original),second=download("IMG_0001.jpg",next);
        var one=DocumentQueueFiles.saveCopy(first,output,true);
        assertThrows(IOException.class,()->DocumentQueueFiles.saveCopy(second,one,false));
        var two=DocumentQueueFiles.saveCopy(second,output,true);
        assertEquals("IMG_0001 (2).jpg",two.getFileName().toString());
        Files.write(second.path(),original);
        assertThrows(IOException.class,()->DocumentQueueFiles.saveCopy(second,output,true));
        DocumentQueueFiles.release(new Local(first.item(),one));
        assertArrayEquals(original,Files.readAllBytes(one));assertArrayEquals(next,Files.readAllBytes(two));
        try(var entries=Files.list(output)){assertEquals(2,entries.count());}
    }
    private static byte[] image(int width,int height,Color color)throws IOException{
        var image=new BufferedImage(width,height,BufferedImage.TYPE_INT_ARGB);
        var graphics=image.createGraphics();graphics.setColor(color);graphics.fillRect(0,0,width-10,height-10);graphics.dispose();
        var out=new ByteArrayOutputStream();ImageIO.write(image,"png",out);return out.toByteArray();
    }
    @Test void multipleImagesSurviveSavingAndExpiryAsIndependentOriginalLayers()throws Exception{
        var first=image(3072,256,Color.RED);var second=image(120,400,Color.GREEN);
        var copies=List.of(download("logo.png",first),download("artwork.png",second));
        var images=DocumentMedia.artwork(copies,true);
        assertEquals(3072,images.get(0).sourceWidth());assertTrue(images.get(0).image().getWidth()<=1024);
        var publication=BannerDocuments.create(72,24,"IN");
        BusinessCardsPanel.placeImageLayers(publication,0,images,true);
        var elements=publication.pages.get(0).objects;
        assertEquals(2,elements.size());assertNotEquals(elements.get(0).asset,elements.get(1).asset);
        assertEquals(12, elements.get(0).width/elements.get(0).height,.001);
        assertTrue(elements.get(1).x>=elements.get(0).x+elements.get(0).width);
        for(var path:publication.assetFiles.values())assertTrue(path.startsWith(root));
        Path design=root.resolve("banner.sspub");
        PublicationLargeFiles.write(design,publication);
        copies.forEach(DocumentQueueFiles::release);
        var saved=PublicationLargeFiles.read(design,root.resolve("reopened"));
        assertArrayEquals(first,saved.assetBytes(elements.get(0).asset));
        assertArrayEquals(second,saved.assetBytes(elements.get(1).asset));
    }
    @Test void imageStudioOnlyReceivesALevelOfDetailThatItsProcessorAccepts()throws Exception{
        var source=image(4032,3024,Color.RED);
        var file=download("photo.png",source);
        var workingCopy=DocumentMedia.forImageStudio(file);
        assertTrue(workingCopy.sourceWidth()<4032);
        StudioImageFile.validatePhoto(workingCopy.bytes());
        assertArrayEquals(source,Files.readAllBytes(file.path()));
    }
    @Test void contactSheetKeepsSelectionOrderAndDropsTemporaryCopies()throws Exception{
        byte[] landscape=image(240,120,Color.RED),portrait=image(120,240,Color.BLUE);
        var a=file("original.png",landscape);var b=file("photo.png",portrait);
        var downloads=new DocumentQueueFiles(root,CLOCK,request->{
            var data=request.get("id").getAsString().equals(a.id().toString())?landscape:portrait;
            return json("bytes",Base64.getEncoder().encodeToString(data),"offset",0);
        });
        var sheet=DocumentMedia.previewImages(List.of(b,a),downloads).image();
        assertEquals(Color.BLUE.getRGB(),sheet.getRGB(300,200));
        assertEquals(Color.RED.getRGB(),sheet.getRGB(900,200));
        assertFalse(DocumentMedia.canPreviewTogether(List.of(a,a,a,a,a,a,b)));
        assertFalse(DocumentMedia.canPreviewTogether(List.of(a,file("text.pdf",portrait))));
        try(var entries=Files.list(root)){assertEquals(0,entries.count());}
    }
    @Test void signOutClearsPrivateArtworkIncludingUndoHistory()throws Exception{
        var local=download("guest.png",image(160,150,Color.RED));
        var uploaded=DocumentMedia.artwork(List.of(local),true).get(0);
        SwingUtilities.invokeAndWait(()->{
            try{
                var banner=new BusinessCardsPanel(false,true);
                banner.insertImageLayer(uploaded);
                assertTrue(banner.output().assetFiles.containsValue(local.path()));
                banner.signedOut();
                assertTrue(banner.output().assetFiles.isEmpty());
                var history=BusinessCardsPanel.class.getDeclaredField("undoHistory");
                history.setAccessible(true);assertTrue(((Deque<?>)history.get(banner)).isEmpty());
                new BadgeCardsPanel().signedOut();
            }catch(Exception e){throw new AssertionError(e);}
        });
    }
    @Test void pickedTemplateFinishesOpeningBeforeQueueLayersAreAdded()throws Exception{
        var banner=BannerDocuments.create(72,24,"IN");
        var path=root.resolve("current.sspub");PublicationLargeFiles.write(path,banner);
        var images=List.of(download("first.png",image(205,90,Color.RED)),download("second.png",image(120,200,Color.BLUE)));
        var inserted=new java.util.concurrent.CompletableFuture<publishing.Publication>();
        SwingUtilities.invokeAndWait(()->{
            try{
                var editor=new BusinessCardsPanel(false,true);
                var field=BusinessCardsPanel.class.getDeclaredField("status");field.setAccessible(true);
                ((JLabel)field.get(editor)).addPropertyChangeListener("text",event->{
                    if(event.getNewValue().toString().contains("image layers added")){
                        inserted.complete(editor.output());
                    }
                });
                editor.openDocument(path);
                editor.receiveQueuedAfterPicker(images);
            }catch(Exception ex){inserted.completeExceptionally(ex);}
        });
        var result=inserted.get(15,java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(banner.width,result.width,.01);assertEquals(banner.height,result.height,.01);
        assertEquals(2,result.assetFiles.size());
        assertEquals(2,result.pages.get(0).objects.size());
    }
    @Test void mixedBatchUsesEveryPdfPageAndTheImage()throws Exception{
        var data=new ByteArrayOutputStream();
        try(var pdf=new PDDocument()){pdf.addPage(new PDPage());pdf.addPage(new PDPage());pdf.save(data);}
        var local=download("letter.pdf",data.toByteArray());
        assertEquals(2,DocumentMedia.preview(local,1).pages());
        try(var print=new DocumentMedia.PrintSet()){
            print.add(local);print.add(download("artwork.png",image(80,100,Color.BLUE)));
            PageFormat format=new PageFormat();var book=print.book(format);assertEquals(3,book.getNumberOfPages());
            for(int i=0;i<3;i++){
                var canvas=new BufferedImage(800,1100,BufferedImage.TYPE_INT_RGB);
                var g=canvas.createGraphics();
                try{assertEquals(Printable.PAGE_EXISTS,book.getPrintable(i).print(g,format,i));}finally{g.dispose();}
            }
        }
    }
    /** Opt in after checking the driver and port with tools/test-document-print.ps1. */
    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named="smartstudio.checkWindowsPdf",matches="true")
    void mixedQueueBatchReachesOnlyTheWindowsVirtualPdfPrinter()throws Exception{
        String service="Microsoft Print to PDF";
        var printer=Arrays.stream(PrinterJob.lookupPrintServices()).filter(p->service.equals(p.getName())).findFirst().orElseThrow();
        var destination=root.resolve("virtual-batch.pdf");
        var settings=new javax.print.attribute.HashPrintRequestAttributeSet();
        settings.add(new javax.print.attribute.standard.Destination(destination.toUri()));
        settings.add(javax.print.attribute.standard.MediaSizeName.NA_LETTER);
        assertTrue(printer.isAttributeCategorySupported(javax.print.attribute.standard.Destination.class));
        var job=PrinterJob.getPrinterJob();job.setPrintService(printer);job.setJobName("SmartStudio queue test");
        PrintMargins.apply(job,settings);
        var data=new ByteArrayOutputStream();
        try(var pdf=new PDDocument()){pdf.addPage(new PDPage());pdf.addPage(new PDPage());pdf.save(data);}
        byte[] docx;
        try(var writer=new WordEngine(null,false,events->{})){
            writer.request("key","args","Customer print example".chars().mapToObj(c->new int[]{c,0}).toList());
            docx=writer.request("docx").data();
        }
        var letter=download("instructions.docx",docx);
        assertEquals(1,DocumentMedia.preview(letter,0).pages());
        try(var print=new DocumentMedia.PrintSet()){
            print.add(download("portrait.png",image(320,400,Color.BLUE)));
            print.add(download("copy.pdf",data.toByteArray()));
            print.add(letter);
            job.setPageable(print.book(job.getPageFormat(settings)));
            assertEquals(service,job.getPrintService().getName());
            job.print(settings);
        }
        long deadline=System.nanoTime()+Duration.ofSeconds(60).toNanos();
        while(System.nanoTime()<deadline){
            if(Files.isRegularFile(destination)&&Files.size(destination)>0){
                try(var printed=PDDocument.load(Files.readAllBytes(destination))){
                    assertEquals(4,printed.getNumberOfPages());
                    var renderer=new org.apache.pdfbox.rendering.PDFRenderer(printed);
                    assertTrue(hasInk(renderer.renderImage(0)));
                    assertTrue(hasInk(renderer.renderImage(3)));
                    return;
                }catch(IOException pending){/* The driver is still flushing the file. */}
            }
            Thread.sleep(150);
        }
        fail("The virtual PDF driver did not return a readable batch.");
    }
    private static boolean hasInk(BufferedImage page){
        for(int y=0;y<page.getHeight();y++)for(int x=0;x<page.getWidth();x++)
            if((page.getRGB(x,y)&0x00ffffff)!=0x00ffffff)return true;
        return false;
    }
    private static JsonObject row(String name,String state,String number){
        return json("id",number,"revision",1,"submittedAt",NOW-7200000,"expiresAt",NOW+86400000L*(state.equals("INBOX")?13:2),
            "sender",json("name",name,"phone","+592 600 0000","guest",true),"notes","Please print 2 copies on A4.","status",state,
            "files",List.of(json("index",0,"name","Print list.xlsx","size",126500,"sha256","1".repeat(64),"blocked",false),
                json("index",1,"name","Artwork.png","size",890200,"sha256","2".repeat(64),"blocked",false)));
    }
    private static JsonObject listing(JsonObject...rows){
        return json("now",NOW,"storeName","Skeldon","items",rows,"more",false,"warning","");
    }
    @Test void queueRetainsTheCorrectSelectionAndClearsDetailsWhenARowExpires()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            var panel=new StudioDocumentQueuePanel(f->fail(),(target,f)->fail());
            StudioVisuals.styleTree(panel);
            var a=row("Kiran Singh","IN_PROGRESS",UUID.randomUUID().toString());
            var b=row("Anna James","INBOX",UUID.randomUUID().toString());
            panel.showList(listing(a),true);
            var tables=new ArrayList<JTable>();find(panel,tables);
            var jobs=tables.stream().filter(t->t.getColumnCount()==4).findFirst().orElseThrow();
            var files=tables.stream().filter(t->t.getColumnCount()==2).findFirst().orElseThrow();
            jobs.setRowSelectionInterval(0,0);files.setRowSelectionInterval(0,1);
            panel.showList(listing(b,a),false);
            assertEquals(1,jobs.getSelectedRow());assertEquals(2,files.getSelectedRowCount());
            for(int w:List.of(1366,900,820,650)){
                int h=w==820?440:750;
                panel.setSize(w,h);
                for(var listener:panel.getComponentListeners())listener.componentResized(new java.awt.event.ComponentEvent(panel,java.awt.event.ComponentEvent.COMPONENT_RESIZED));
                layout(panel);layout(panel);
                assertTrue(jobs.getHeight()>=60&&files.getHeight()>=60,"Readable queue and files at "+w);
                var image=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
                var g=image.createGraphics();panel.paint(g);g.dispose();
                try{ImageIO.write(image,"png",Path.of("target","document-queue-"+w+".png").toFile());}
                catch(IOException e){throw new UncheckedIOException(e);}
            }
            panel.showList(listing(b),false);assertEquals(-1,jobs.getSelectedRow());assertEquals(0,files.getRowCount());
            panel.showList(listing(row("Guest","ARCHIVING",UUID.randomUUID().toString())),true);
            assertEquals("Saving",jobs.getValueAt(0,3));
            panel.reset();
        });
    }
    private static void layout(Container parent){parent.doLayout();for(var c:parent.getComponents())if(c instanceof Container n)layout(n);}
    private static void find(Container parent,List<JTable> tables){
        for(var c:parent.getComponents())if(c instanceof JTable table)tables.add(table);else if(c instanceof Container n)find(n,tables);
    }
}

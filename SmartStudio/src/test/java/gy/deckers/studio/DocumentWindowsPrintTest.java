package gy.deckers.studio;

import java.awt.print.PrinterJob;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.print.*;
import javax.print.attribute.HashPrintRequestAttributeSet;
import javax.print.attribute.standard.*;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DocumentWindowsPrintTest {
    @TempDir Path output;
    private static final String SERVICE="Microsoft Print to PDF";
    public static void main(String[] arguments)throws Exception{
        if(!Boolean.getBoolean("smartstudio.checkWindowsPdf"))throw new IllegalStateException("Use test-document-print.ps1");
        assertEquals(Path.of(System.getProperty("java.home")).resolveSibling("documents/program"),WordEngine.runtime());
        var check=new DocumentWindowsPrintTest();
        check.output=Files.createTempDirectory("SmartStudio-virtual-print-");
        try{check.onlySelectedPageReachesWindowsVirtualPdfPrinter();}
        finally{
            Files.deleteIfExists(check.output.resolve("second-page.pdf"));
            Files.deleteIfExists(check.output);
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    @EnabledIfSystemProperty(named="smartstudio.checkWindowsPdf",matches="true")
    void onlySelectedPageReachesWindowsVirtualPdfPrinter()throws Exception{
        var printer=Arrays.stream(PrinterJob.lookupPrintServices())
                .filter(p->SERVICE.equals(p.getName())).findFirst().orElseThrow();
        var job=PrinterJob.getPrinterJob();
        job.setPrintService(printer);
        job.setJobName("SmartStudio virtual PDF check "+UUID.randomUUID());
        assertEquals(SERVICE,job.getPrintService().getName());
        Path destination=output.resolve("second-page.pdf");
        var settings=new HashPrintRequestAttributeSet();
        settings.add(new Destination(destination.toUri()));
        settings.add(new PageRanges(2,2));
        settings.add(MediaSizeName.NA_LETTER);
        settings.add(new Copies(1));
        settings.add(Sides.ONE_SIDED);
        assertTrue(printer.isAttributeCategorySupported(Destination.class));
        assertTrue(printer.isAttributeCategorySupported(PageRanges.class));
        DocumentPreview.validateSides(job,settings);
        byte[] bytes;
        try(var writer=new WordEngine(null,false,events->{})){
            writer.request("applyLayout","args",Map.of("Width",21590,"Height",27940,"LeftMargin",2000,
                    "RightMargin",2000,"TopMargin",2000,"BottomMargin",2000,"columns",1));
            writer.request("key","args","Short".chars().mapToObj(c->new int[]{c,0}).toList());
            writer.request("command","name","InsertPagebreak");
            writer.request("key","args","Second page contains a much longer line of unsaved text".chars().mapToObj(c->new int[]{c,0}).toList());
            bytes=writer.request("pdf").data();
        }
        int expected;
        try(var preview=PDDocument.load(bytes)){
            assertEquals(2,preview.getNumberOfPages());
            expected=rightEdge(preview,1);
            assertTrue(expected>rightEdge(preview,0)+100);
        }
        DocumentPreview.printSnapshot(job,settings,bytes,new AtomicBoolean(true));
        assertFalse(Files.exists(destination));
        assertEquals(SERVICE,job.getPrintService().getName());
        DocumentPreview.printSnapshot(job,settings,bytes,new AtomicBoolean(false));
        // Windows may create the destination before a previous job leaves the queue.
        // Avoid holding a file handle while the PDF driver is trying to open it.
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
        while(true){
            if(Files.isRegularFile(destination)&&Files.size(destination)>0)try(var printed=PDDocument.load(Files.readAllBytes(destination))){
                assertEquals(1,printed.getNumberOfPages());
                var media=printed.getPage(0).getMediaBox();
                assertEquals(612,media.getWidth(),1);
                assertEquals(792,media.getHeight(),1);
                assertEquals(expected,rightEdge(printed,0),5);
                return;
            }catch(java.io.IOException pending){
                if(System.nanoTime()>=deadline)throw pending;
            }
            if(System.nanoTime()>=deadline)throw new java.io.IOException("Windows did not finish the virtual print file.");
            Thread.sleep(250);
        }
    }

    private static int rightEdge(PDDocument pdf,int page)throws Exception{
        var pixels=new PDFRenderer(pdf).renderImageWithDPI(page,72);
        for(int x=pixels.getWidth()-1;x>=0;x--)
            for(int y=0;y<pixels.getHeight();y++)if((pixels.getRGB(x,y)&255)<150)return x;
        throw new AssertionError("Blank page");
    }
}

package gy.deckers.studio;

import org.junit.jupiter.api.Test;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.print.*;
import javax.print.attribute.HashPrintRequestAttributeSet;
import javax.print.attribute.PrintRequestAttributeSet;
import javax.print.attribute.standard.Sides;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class StudioPrintingTest {
    @Test void separateBadgeSidesSubmitTwoJobsWithOneRecordSave() throws Exception {
        var settings = new HashPrintRequestAttributeSet(Sides.ONE_SIDED);
        var calls = new ArrayList<String>();
        var job = new RecordingPrinter(settings, calls);
        Printable front = StudioPrinting.printable(redImage(), 240, 120);
        Printable back = StudioPrinting.printable(redImage(), 240, 120);
        job.setJobName("Badge — front");
        job.setPrintable(front);

        StudioPrinting.printJobs(job, settings, "Badge", back, () -> calls.add("save record"));

        assertEquals(List.of("save record", "Badge — front", "Badge — back"), calls);
        assertEquals(List.of(front, back), job.pages);
    }

    @Test void secondJobFailureReportsThatTheFrontWasAlreadySent() {
        var settings = new HashPrintRequestAttributeSet(Sides.ONE_SIDED);
        var calls = new ArrayList<String>();
        var job = new RecordingPrinter(settings, calls);
        job.failBack = true;
        job.setJobName("Badge — front");
        Printable side = StudioPrinting.printable(redImage(), 240, 120);
        job.setPrintable(side);

        var error = assertThrows(PrinterException.class,
                () -> StudioPrinting.printJobs(job, settings, "Badge", side, () -> calls.add("save record")));
        assertTrue(error.getMessage().contains("The front job was sent. The back job failed."));
        assertEquals(List.of("save record", "Badge — front"), calls);
    }

    private static final class RecordingPrinter extends PrinterJob {
        private final PrintRequestAttributeSet settings;
        private final List<String> calls;
        private final List<Printable> pages = new ArrayList<>();
        private Printable current;
        private String name;
        private boolean failBack;

        RecordingPrinter(PrintRequestAttributeSet settings, List<String> calls) {
            this.settings = settings;
            this.calls = calls;
        }
        @Override public void setPrintable(Printable page) { current = page; }
        @Override public void setPrintable(Printable page, PageFormat format) { setPrintable(page); }
        @Override public void setPageable(Pageable document) { throw new UnsupportedOperationException(); }
        @Override public boolean printDialog() { throw new UnsupportedOperationException(); }
        @Override public PageFormat pageDialog(PageFormat page) { throw new UnsupportedOperationException(); }
        @Override public PageFormat defaultPage(PageFormat page) { return page; }
        @Override public PageFormat validatePage(PageFormat page) { return page; }
        @Override public void print() { throw new UnsupportedOperationException(); }
        @Override public void print(PrintRequestAttributeSet attributes) throws PrinterException {
            assertSame(settings, attributes);
            if (failBack && !pages.isEmpty()) throw new PrinterException("Test printer error");
            calls.add(name);
            pages.add(current);
        }
        @Override public void setCopies(int copies) { throw new UnsupportedOperationException(); }
        @Override public int getCopies() { return 1; }
        @Override public String getUserName() { return "test"; }
        @Override public void setJobName(String name) { this.name = name; }
        @Override public String getJobName() { return name; }
        @Override public void cancel() { throw new UnsupportedOperationException(); }
        @Override public boolean isCancelled() { return false; }
    }

    private PageFormat page() {
        Paper paper=new Paper();paper.setSize(600,800);paper.setImageableArea(20,30,560,740);
        PageFormat page=new PageFormat();page.setPaper(paper);return page;
    }
    private BufferedImage redImage() {
        BufferedImage image=new BufferedImage(300,150,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=image.createGraphics();g.setColor(Color.RED);g.fillRect(0,0,300,150);g.dispose();return image;
    }
    @Test void badgeKeepsPhysicalSizeAndOnlyPrintsOnePage() throws Exception {
        BufferedImage output=new BufferedImage(600,800,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=output.createGraphics();
        try {
            Printable content=StudioPrinting.printable(redImage(),240,120);
            assertEquals(Printable.PAGE_EXISTS,content.print(g,page(),0));
            assertEquals(Color.RED.getRGB(),output.getRGB(180,340));
            assertEquals(Color.RED.getRGB(),output.getRGB(419,459));
            assertEquals(Color.BLACK.getRGB(),output.getRGB(179,340));
            assertEquals(Color.BLACK.getRGB(),output.getRGB(420,459));
            assertEquals(Printable.NO_SUCH_PAGE,content.print(g,page(),1));
            assertThrows(PrinterException.class,()->StudioPrinting.printable(redImage(),800,600).print(g,page(),0));
        } finally {g.dispose();}
    }
    @Test void badgeRotatesToFitPortraitCardPaperWithoutShrinking() throws Exception {
        Paper paper=new Paper();paper.setSize(120,240);paper.setImageableArea(0,0,120,240);
        PageFormat page=new PageFormat();page.setPaper(paper);
        BufferedImage output=new BufferedImage(120,240,BufferedImage.TYPE_INT_RGB);
        BufferedImage image=redImage();image.setRGB(0,0,Color.BLUE.getRGB());
        Graphics2D g=output.createGraphics();
        try {
            assertEquals(Printable.PAGE_EXISTS,StudioPrinting.printable(image,240,120).print(g,page,0));
            assertEquals(Color.RED.getRGB(),output.getRGB(0,120));
            assertEquals(Color.RED.getRGB(),output.getRGB(119,239));
            assertEquals(Color.BLUE.getRGB(),output.getRGB(119,0));
        } finally {g.dispose();}
    }

    @Test void imageFitsPrintableAreaAndPreservesAspectRatio() throws Exception {
        BufferedImage output=new BufferedImage(600,800,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=output.createGraphics();
        try {
            StudioPrinting.printable(redImage(),0,0).print(g,page(),0);
            assertEquals(Color.RED.getRGB(),output.getRGB(20,260));
            assertEquals(Color.RED.getRGB(),output.getRGB(579,539));
            assertEquals(Color.BLACK.getRGB(),output.getRGB(20,259));
            assertEquals(Color.BLACK.getRGB(),output.getRGB(580,539));
        } finally {g.dispose();}
    }

    @Test void passportRequestsOnlyPaperAdvertisedByTheDriver(){
        javax.print.PrintService service=(javax.print.PrintService)java.lang.reflect.Proxy.newProxyInstance(
            getClass().getClassLoader(),new Class<?>[]{javax.print.PrintService.class},(proxy,method,args)->{
                if(method.getName().equals("getSupportedAttributeValues"))return new javax.print.attribute.standard.Media[]{javax.print.attribute.standard.MediaSizeName.ISO_A4};
                return null;
            });
        assertNull(StudioPrinting.passportMedia(service),"Do not send a synthetic paper ID to a real printer");
        var exact=StudioPrinting.passportMedia(null);
        javax.print.PrintService photo=(javax.print.PrintService)java.lang.reflect.Proxy.newProxyInstance(
            getClass().getClassLoader(),new Class<?>[]{javax.print.PrintService.class},(proxy,method,args)->{
                if(method.getName().equals("getSupportedAttributeValues"))return new javax.print.attribute.standard.Media[]{javax.print.attribute.standard.MediaSizeName.ISO_A4,exact};
                return null;
            });
        assertSame(exact,StudioPrinting.passportMedia(photo));
    }

    @Test void slowPrinterSetupDoesNotBlockSwingAndCancellationAllowsRetry()throws Exception{
        var entered=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1);
        var cancelled=new java.util.concurrent.CountDownLatch(1);
        var retryDone=new java.util.concurrent.CountDownLatch(1);
        var failure=new java.util.concurrent.atomic.AtomicReference<Throwable>();
        try{
            javax.swing.SwingUtilities.invokeAndWait(()->StudioPrinting.prepare(null,text->{
                assertTrue(javax.swing.SwingUtilities.isEventDispatchThread());
                if(text.equals("Printing cancelled."))cancelled.countDown();
            },()->{assertFalse(javax.swing.SwingUtilities.isEventDispatchThread());entered.countDown();release.await();return null;}));
            assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS));
            javax.swing.SwingUtilities.invokeAndWait(()->{
                try{assertThrows(IllegalStateException.class,()->StudioPrinting.prepare(null,text->{},()->null));}
                catch(Throwable ex){failure.set(ex);}
            });
        }finally{release.countDown();}
        assertTrue(cancelled.await(5,java.util.concurrent.TimeUnit.SECONDS));
        if(failure.get()!=null)throw new AssertionError(failure.get());
        javax.swing.SwingUtilities.invokeAndWait(()->StudioPrinting.prepare(null,text->{if(text.equals("Printing cancelled."))retryDone.countDown();},()->null));
        assertTrue(retryDone.await(5,java.util.concurrent.TimeUnit.SECONDS));
    }
}

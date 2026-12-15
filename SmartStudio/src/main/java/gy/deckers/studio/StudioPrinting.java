package gy.deckers.studio;

import javax.swing.*;
import javax.print.attribute.PrintRequestAttributeSet;
import javax.print.attribute.standard.Destination;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.print.*;
import java.util.function.Consumer;

/** Prints rendered content, independent of preview zoom and workspace controls. */
final class StudioPrinting {
    private static boolean printing;
    private StudioPrinting() { }

    static Printable printable(BufferedImage image, double widthPoints, double heightPoints) {
        return (graphics, page, index) -> {
            if (index != 0) return Printable.NO_SUCH_PAGE;
            boolean actualSize = widthPoints > 0 && heightPoints > 0;
            double width = widthPoints, height = heightPoints;
            if (!actualSize) {
                double scale = Math.min(page.getImageableWidth() / image.getWidth(),
                        page.getImageableHeight() / image.getHeight());
                width = image.getWidth() * scale;
                height = image.getHeight() * scale;
            }
            boolean rotate = actualSize && rotateToFit(width,height,page);
            double occupiedWidth = rotate ? height : width, occupiedHeight = rotate ? width : height;
            Graphics2D draw = (Graphics2D) graphics.create();
            try {
                draw.translate(page.getImageableX() + (page.getImageableWidth() - occupiedWidth) / 2,
                        page.getImageableY() + (page.getImageableHeight() - occupiedHeight) / 2);
                if (rotate) {
                    draw.translate(height, 0);
                    draw.rotate(Math.PI / 2);
                }
                draw.setColor(Color.WHITE);
                draw.fill(new java.awt.geom.Rectangle2D.Double(0, 0, width, height));
                draw.scale(width / image.getWidth(), height / image.getHeight());
                draw.drawImage(image, 0, 0, null);
            } finally { draw.dispose(); }
            return Printable.PAGE_EXISTS;
        };
    }

    static boolean rotateToFit(double width,double height,PageFormat page) throws PrinterException {
        double availableWidth=page.getImageableWidth()+.5, availableHeight=page.getImageableHeight()+.5;
        if(width<=availableWidth&&height<=availableHeight)return false;
        if(height<=availableWidth&&width<=availableHeight)return true;
        throw new PrinterException("The badge does not fit the printable area. Choose larger paper or change the printer orientation/margins.");
    }

    static void print(Component owner, BufferedImage image, String title, double widthPoints,
                      double heightPoints, Consumer<String> status) {
        print(owner,image,null,false,title,widthPoints,heightPoints,status,()->{},()->{});
    }

    static void print(Component owner, BufferedImage image, BufferedImage back, boolean manualFlip, String title,
                      double widthPoints, double heightPoints, Consumer<String> status, Runnable accepted, Runnable sent) {
        if(printing)throw new IllegalStateException("Wait for the current print job before starting another card.");
        prepare(owner,status,()->{
            PrinterJob job = PrinterJob.getPrinterJob();
            job.setJobName(back == null || manualFlip ? title : title + " — front");
            javax.print.attribute.PrintRequestAttributeSet settings = new javax.print.attribute.HashPrintRequestAttributeSet();
            // Keep the selected printer's paper and tray defaults.
            settings.add(javax.print.attribute.standard.Sides.ONE_SIDED);
            PrintMargins.apply(job,settings);
            if (!job.printDialog(settings)) return null;
            PrintMargins.apply(job,settings);
            if(back!=null) {
                if (manualFlip) settings.add(new javax.print.attribute.standard.Copies(1));
                else if (settings.get(Destination.class) != null) {
                    throw new PrinterException("Choose a printer for separate front and back jobs. Use Export PDF to save both sides to a file.");
                }
                settings.add(javax.print.attribute.standard.Sides.ONE_SIDED);
            }
            PageFormat actual=job.getPageFormat(settings);
            if(widthPoints>0&&heightPoints>0)rotateToFit(widthPoints,heightPoints,actual);
            job.setPrintable(printable(image, widthPoints, heightPoints),actual);
            Printable backPage = back == null ? null : printable(back, widthPoints, heightPoints);
            var media=widthPoints>0&&heightPoints>0?null:PrintCheck.imageMedia(image,actual);
            return () -> {
                if(media!=null&&!media.warnings().isEmpty()&&!PrintCheck.review(owner,"Continue to printer…",()->media)){
                    printing=false;status.accept("Printing cancelled.");return;
                }
                send(owner,job,settings,title,backPage,manualFlip,status,sent,accepted);
            };
        });
    }

    static void printPassport(Component owner, Printable printable, Consumer<String> status) {
        printPassport(owner,printable,status,()->{});
    }
    static void printPassport(Component owner, Printable printable, Consumer<String> status,Runnable sent) {
        printPassport(owner,printable,status,sent,page->{});
    }

    @FunctionalInterface interface CheckPage {void check(PageFormat page) throws PrinterException;}

    static void printPassport(Component owner, Printable printable, Consumer<String> status,Runnable sent,CheckPage check) {
        if(printing)throw new IllegalStateException("Wait for the current print job to finish.");
        prepare(owner,status,()->{
            PrinterJob job=PrinterJob.getPrinterJob();job.setJobName("Passport photos — 4 × 6");
            var settings=new javax.print.attribute.HashPrintRequestAttributeSet();
            var media=passportMedia(job.getPrintService());
            if(media!=null)settings.add(media);
            settings.add(javax.print.attribute.standard.OrientationRequested.PORTRAIT);
            settings.add(javax.print.attribute.standard.Sides.ONE_SIDED);
            PrintMargins.apply(job,settings);
            if(!job.printDialog(settings))return null;
            // Discard inherited application margins, then ask the selected driver for its hardware area.
            PrintMargins.apply(job,settings);
            PageFormat actual=job.getPageFormat(settings);
            check.check(actual);
            job.setPrintable(printable,actual);
            return () -> send(owner, job, settings, "Passport photos", null, false, status, sent, () -> {});
        });
    }

    /** Native driver discovery and preferences may block on Windows/spooler/network IO. */
    static void prepare(Component owner,Consumer<String> status,java.util.concurrent.Callable<Runnable> task){
        if(printing)throw new IllegalStateException("Wait for the current print job to finish.");
        printing=true;status.accept("Opening printer settings…");
        new SwingWorker<Runnable,Void>(){
            protected Runnable doInBackground()throws Exception{return task.call();}
            protected void done(){
                try{
                    Runnable next=get();
                    if(next==null){printing=false;status.accept("Printing cancelled.");}
                    else next.run();
                }catch(Exception ex){
                    printing=false;status.accept("Could not open printer settings.");
                    Throwable cause=ex.getCause()==null?ex:ex.getCause();
                    JOptionPane.showMessageDialog(owner,cause.getMessage(),"Print",JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private static final javax.print.attribute.standard.MediaSizeName PASSPORT_PAPER = new javax.print.attribute.standard.MediaSizeName(10000) {
        public String toString(){return "4x6-photo";}
    };
    static {
        new javax.print.attribute.standard.MediaSize(4,6,javax.print.attribute.Size2DSyntax.INCH,PASSPORT_PAPER);
    }
    static javax.print.attribute.standard.MediaSizeName passportMedia(javax.print.PrintService service) {
        if(service!=null) {
            Object supported=service.getSupportedAttributeValues(javax.print.attribute.standard.Media.class,null,null);
            if(supported instanceof javax.print.attribute.standard.Media[] media)for(var item:media) {
                if(item instanceof javax.print.attribute.standard.MediaSizeName name) {
                    var size=javax.print.attribute.standard.MediaSize.getMediaSizeForName(name);
                    if(size!=null&&Math.abs(size.getX(javax.print.attribute.Size2DSyntax.INCH)-4)<.01
                            &&Math.abs(size.getY(javax.print.attribute.Size2DSyntax.INCH)-6)<.01)return name;
                }
            }
        }
        // A private, synthetic media ID is not a valid driver paper selection.
        // If no exact supported size is advertised, let Printer Properties select it.
        return service==null?PASSPORT_PAPER:null;
    }

    static void printJobs(PrinterJob job, PrintRequestAttributeSet settings, String title,
                          Printable separateBack, Runnable beforePrint) throws PrinterException {
        beforePrint.run();
        job.print(settings);
        if (separateBack == null) return;
        try {
            job.setJobName(title + " — back");
            job.setPrintable(separateBack, job.getPageFormat(settings));
            job.print(settings);
        } catch (PrinterException | RuntimeException ex) {
            var failure = new PrinterException("The front job was sent. The back job failed. " + ex.getMessage());
            failure.initCause(ex);
            throw failure;
        }
    }

    private static void send(Component owner, PrinterJob job, PrintRequestAttributeSet settings,
                             String title, Printable back, boolean manualFlip, Consumer<String> status,
                             Runnable sent, Runnable beforePrint) {
        status.accept("Sending to printer…");
        new SwingWorker<Void, Void>() {
            protected Void doInBackground() throws PrinterException {
                printJobs(job, settings, title, manualFlip ? null : back, beforePrint);
                return null;
            }
            protected void done() {
                try {
                    get();
                    status.accept(back != null && !manualFlip ? "Front and back jobs sent: " + title : "Print job sent: " + title);
                    if(back != null && manualFlip) {
                        int answer=JOptionPane.showOptionDialog(owner,
                                "The front job has been sent. Wait until the front has physically printed and the card has ejected.\n"
                                +"Flip the same card and reinsert it using the Magicard 300 hand-feed slot.\n"
                                +"Keep Hand Feed Mode ON and use the orientation confirmed with your test card.\n"
                                +"Select Print back only when the card is ready. Cancelling leaves the front printed.",
                                "Magicard 300 — flip and reinsert card",JOptionPane.DEFAULT_OPTION,JOptionPane.INFORMATION_MESSAGE,
                                null,new String[]{"Print back","Cancel"},"Cancel");
                        if(answer==0) {
                            job.setJobName(title+" — back");
                            job.setPrintable(back,job.getPageFormat(settings));
                            send(owner, job, settings, title + " — back", null, false, status, sent, () -> {});
                        } else {printing=false;status.accept("Back printing cancelled. The front job was already sent.");}
                    } else {printing=false;sent.run();}
                }
                catch (Exception ex) {
                    printing=false;
                    Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                    status.accept("Printing failed.");
                    JOptionPane.showMessageDialog(owner, cause.getMessage(), "Print", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }
}

package gy.deckers.studio;

import publishing.*;
import java.awt.*;
import java.awt.geom.Rectangle2D;
import java.awt.print.*;
import javax.print.PrintService;
import javax.print.attribute.*;
import javax.print.attribute.standard.MediaPrintableArea;

/** Sheet layout margins position artwork; they must not clip its external cut marks. */
final class PublicationPrinting {
    static final double POINTS_PER_MM=72/25.4;
    private static final double MARK_REACH_MM=2.55; // 2 mm mark + .5 mm offset + half stroke
    private PublicationPrinting(){}
    // Shift only the print copy. The packer centers the whole grid, even when
    // just its first slot is occupied. Use that slot's final (possibly rotated) size.
    static void centerSingleTransfer(Publication job) {
        var sheet = job.print;
        if (job.sublimationBleed == null || job.pages.size() != 1 || sheet.quantity != 1
                || !job.mergeRows.isEmpty() || sheet.skip != 0 || sheet.duplex
                || Math.abs(sheet.width - 215.9) > .01 || Math.abs(sheet.height - 279.4) > .01) return;
        var layout = SheetLayout.pack(job.width, job.height, sheet);
        if (layout.capacity() == 0) return;
        var slot = layout.placements().get(0);
        sheet.offsetX = (sheet.width - slot.width()) / 2 - slot.x();
        sheet.offsetY = (sheet.height - slot.height()) / 2 - slot.y();
    }
    // A separate one-page print copy keeps offsets off all the full sheets.
    record LastTransfer(int index, Publication centered) {}

    static LastTransfer lastTransfer(Publication job) {
        var sheet = job.print;
        if (job.sublimationBleed == null || sheet.duplex || sheet.booklet || sheet.cutAndStack
                || sheet.skip != 0 || !job.mergeRows.isEmpty() || sheet.quantity < 1
                || Math.abs(sheet.width - 215.9) > .01 || Math.abs(sheet.height - 279.4) > .01) return null;
        var pages = job.pages.stream().filter(page -> !page.reference).toList();
        if (pages.isEmpty() || (pages.size() > 1 && !sheet.mixPages)) return null;
        int capacity = SheetLayout.pack(job.width, job.height, sheet).capacity();
        int total = pages.size() * sheet.quantity;
        if (capacity < 2 || total <= capacity || total % capacity != 1) return null;
        var last = job.copy();
        var page = last.pages.get(job.pages.indexOf(pages.get(pages.size() - 1)));
        last.pages.clear();
        last.pages.add(page);
        last.sublimationResumePage = 0;
        last.print.quantity = 1;
        last.print.mixPages = false;
        centerSingleTransfer(last);
        return new LastTransfer(total / capacity, last);
    }

    static Printable printable(Publication job, LastTransfer last) {
        Printable regular = printable(job);
        if (last == null) return regular;
        Printable centered = printable(last.centered());
        return (graphics, page, index) -> index == last.index()
                ? centered.print(graphics, page, 0) : regular.print(graphics, page, index);
    }

    static void configureNativePipeline(){
        if(System.getProperty("os.name","").toLowerCase(java.util.Locale.ROOT).contains("windows")
                &&System.getProperty("sun.java2d.print.pipeline")==null)
            System.setProperty("sun.java2d.print.pipeline","raster");
    }
    static PrintRequestAttributeSet settings(Publication p,String paper){
        var settings=new HashPrintRequestAttributeSet();
        var media=switch(paper){
            case "A4"->javax.print.attribute.standard.MediaSizeName.ISO_A4;
            case "Legal"->javax.print.attribute.standard.MediaSizeName.NA_LEGAL;
            case "11 × 17"->javax.print.attribute.standard.MediaSizeName.TABLOID;
            case "Custom"->null;
            default->javax.print.attribute.standard.MediaSizeName.NA_LETTER;
        };
        if(media!=null)settings.add(media);
        settings.add(PublicationPrintOptions.sides(p));
        settings.add(p.print.width>p.print.height?javax.print.attribute.standard.OrientationRequested.LANDSCAPE:javax.print.attribute.standard.OrientationRequested.PORTRAIT);
        // Do not probe the default printer for MediaPrintableArea here. The user
        // may select another driver in the native dialog; its hardware area wins.
        return settings;
    }
    static void selectedPrinterArea(Publication p,PrintService selected,PrintRequestAttributeSet settings){
        // The native dialog can insert Java's one-inch default rectangle even
        // though the selected printer supports much smaller hardware margins.
        // Sheet margins belong to the publication; query the chosen device with
        // its final media/tray settings rather than inheriting this extra clip.
        settings.add(requestedArea(p,selected,settings));
    }
    static void selectedPrinterQuality(PrintService selected,PrintRequestAttributeSet settings){
        if(selected==null)return;
        var resolution=new javax.print.attribute.standard.PrinterResolution(600,600,javax.print.attribute.standard.PrinterResolution.DPI);
        for(javax.print.attribute.Attribute candidate:new javax.print.attribute.Attribute[]{resolution,javax.print.attribute.standard.PrintQuality.HIGH,javax.print.attribute.standard.Chromaticity.COLOR}){
            if(settings.get(candidate.getCategory())==null&&selected.isAttributeValueSupported(candidate,null,settings))
                settings.add(candidate);
        }
    }
    static Rectangle2D requiredArea(Publication p){
        return requiredArea(p,true);
    }
    private static Rectangle2D requiredArea(Publication p,boolean marks){
        var layout=SheetLayout.pack(p.width,p.height,p.print);
        var placements = layout.placements();
        if (p.sublimationBleed != null && p.mergeRows.isEmpty() && !p.print.cutAndStack && p.print.quantity > 0) {
            long designs = p.print.mixPages ? p.pages.stream().filter(page -> !page.reference).count() : 1;
            long end = p.print.skip + designs * p.print.quantity;
            if (end > p.print.skip && end <= placements.size()) placements = placements.subList(p.print.skip, (int)end);
        }
        Rectangle2D result=null;
        for(var front:placements){
            for(int side=0;side<(p.print.duplex?2:1);side++){
                var place=side==0?front:SheetLayout.back(front,p.print);
                double reach=p.print.bleed+(marks&&p.print.cropMarks?MARK_REACH_MM:0);
                double x=place.x()+p.print.offsetX+(side==0?0:p.print.backOffsetX);
                double y=place.y()+p.print.offsetY+(side==0?0:p.print.backOffsetY);
                var bounds=new Rectangle2D.Double(x-reach,y-reach,place.width()+2*reach,place.height()+2*reach);
                if(result==null)result=bounds;else result.add(bounds);
            }
        }
        if(result==null)throw new IllegalArgumentException("The item does not fit this sheet.");
        return result;
    }
    static MediaPrintableArea requestedArea(Publication p,PrintService service,PrintRequestAttributeSet settings){
        return PrintMargins.requestedArea(p.print.width,p.print.height,service,settings);
    }
    static void requireFits(Publication p,PageFormat page)throws PrinterException{
        double scale=POINTS_PER_MM;
        if(Math.abs(page.getWidth()-p.print.width*scale)>2||Math.abs(page.getHeight()-p.print.height*scale)>2)
            throw new PrinterException("Printer paper differs from sheet setup. Choose the matching paper and preview again.");
        if (p.sublimationBleed != null) {
            Rectangle2D required = requiredArea(p, false);
            if (required.getWidth() > page.getImageableWidth() / scale + .001
                    || required.getHeight() > page.getImageableHeight() / scale + .001)
                throw new PrinterException("The transfers exceed this printer's imageable area. Choose larger paper or update the sheet setup.");
        }
        // Preserve actual size. The printable can reposition a layout that fits
        // within the hardware area, without changing card dimensions or capacity.
    }
    static PrintCheck.Report mediaCheck(Publication p,PageFormat actual) throws PrinterException {
        requireFits(p,actual);
        double width=actual.getImageableWidth()/POINTS_PER_MM;
        double height=actual.getImageableHeight()/POINTS_PER_MM;
        Rectangle2D artwork=requiredArea(p,false), withMarks=requiredArea(p,true);
        java.util.List<String> warnings=java.util.List.of();
        if(artwork.getWidth()>width+.001||artwork.getHeight()>height+.001)
            warnings=java.util.List.of("Artwork may clip at actual size on this printer. Choose larger media or increase the sheet margins.");
        else if(withMarks.getWidth()>width+.001||withMarks.getHeight()>height+.001)
            warnings=java.util.List.of("Trim marks may clip on this printer. Choose larger media or increase the sheet margins.");
        return new PrintCheck.Report(java.util.List.of("Selected stock "+PrintCheck.size(p.print.width,p.print.height),
                "Printable area "+PrintCheck.size(width,height)),warnings);
    }

    static PrintCheck.Report exactMediaCheck(Publication job,PageFormat actual)throws PrinterException {
        var report=mediaCheck(job,actual);
        double scale=POINTS_PER_MM;
        var printable=new Rectangle2D.Double(actual.getImageableX()/scale-.01,actual.getImageableY()/scale-.01,
                actual.getImageableWidth()/scale+.02,actual.getImageableHeight()/scale+.02);
        if(!printable.contains(requiredArea(job)))return new PrintCheck.Report(report.details(),
                java.util.List.of("Artwork or trim marks may clip at their previewed positions. Increase the sheet margins or choose a printer with a larger printable area."));
        return report;
    }

    static Printable printable(Publication p){
        // Keep a bounded cache of full-resolution assets across native raster bands.
        PublicationRenderer renderer=new PublicationRenderer(p,Integer.MAX_VALUE);int count=renderer.sheets();
        return new Printable(){
          public synchronized int print(Graphics graphics,PageFormat page,int index)throws PrinterException{
            if(index<0||index>=count)return Printable.NO_SUCH_PAGE;
            requireFits(p,page);
            Graphics2D draw=(Graphics2D)graphics.create();
            try{
                draw.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                draw.scale(POINTS_PER_MM,POINTS_PER_MM);
                Rectangle2D bounds=requiredArea(p);
                double width=page.getImageableWidth()/POINTS_PER_MM,height=page.getImageableHeight()/POINTS_PER_MM;
                // Prefer preserving cut marks, but prioritize full-size card artwork
                // when the external marks cannot fit inside the hardware margins.
                if(bounds.getWidth()>width||bounds.getHeight()>height)bounds=requiredArea(p,false);
                draw.translate(fitOffset(bounds.getMinX(),bounds.getMaxX(),page.getImageableX()/POINTS_PER_MM,width),
                        fitOffset(bounds.getMinY(),bounds.getMaxY(),page.getImageableY()/POINTS_PER_MM,height));
                // Draw original assets/text into the driver's raster bands. A
                // separate 300-DPI sheet would discard detail before spooling.
                renderer.sheet(draw,index);
            }finally{draw.dispose();}
            return Printable.PAGE_EXISTS;
          }
        };
    }
    private static double fitOffset(double start,double end,double printableStart,double length){
        if(end-start>length+0.001)return 0;
        return Math.max(printableStart-start,Math.min(0,printableStart+length-end));
    }
}

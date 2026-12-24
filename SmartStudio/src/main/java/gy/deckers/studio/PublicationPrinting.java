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
    static final double MARK_REACH_MM=2.55; // 2 mm mark + .5 mm offset + half stroke
    private PublicationPrinting(){}
    static boolean needsLargerSheet(Publication job) {
        return job.sublimationBleed != null && SheetLayout.pack(job.width, job.height, job.print).capacity() == 0;
    }

    // Try the larger stock only on an output copy. Preserve rotation and custom margins.
    static boolean tryTabloid(Publication job) {
        var sheet = job.print;
        double width = sheet.width, height = sheet.height;
        double[] stock = BusinessCardPaper.size("11 × 17", 0, 0);
        sheet.width = stock[0];
        sheet.height = stock[1];
        if (!needsLargerSheet(job)) return true;
        sheet.width = width;
        sheet.height = height;
        return false;
    }
    // Shift only the print copy. The packer centers the whole grid, even when
    // just its first slot is occupied. Use that slot's final (possibly rotated) size.
    static void prepareTransferLayout(Publication job) {
        var sheet = job.print;
        if (job.sublimationBleed == null || sheet.cutAndStack || sheet.booklet
                || !job.mergeRows.isEmpty() || sheet.skip != 0 || sheet.duplex
                || Math.abs(sheet.width - 215.9) > .01 || Math.abs(sheet.height - 279.4) > .01) return;
        var layout = SheetLayout.pack(job.width, job.height, sheet);
        // A full wrap needs the same clearance on every sheet. Relax only
        // default margins on the output copy. Hardware limits are checked later.
        if (layout.capacity() == 0) {
            boolean horizontal = sheet.left == 5 && sheet.right == 5;
            boolean vertical = sheet.top == 5 && sheet.bottom == 5;
            for (double margin : new double[]{25.4 / 8, 0}) {
                if (horizontal) {
                    sheet.left = sheet.right = margin;
                    layout = SheetLayout.pack(job.width, job.height, sheet);
                    if (layout.capacity() > 0) break;
                    sheet.left = sheet.right = 5;
                }
                if (vertical) {
                    sheet.top = sheet.bottom = margin;
                    layout = SheetLayout.pack(job.width, job.height, sheet);
                    if (layout.capacity() > 0) break;
                    if (horizontal) {
                        sheet.left = sheet.right = margin;
                        layout = SheetLayout.pack(job.width, job.height, sheet);
                        if (layout.capacity() > 0) break;
                        sheet.left = sheet.right = 5;
                    }
                    sheet.top = sheet.bottom = 5;
                }
            }
        }
        if (layout.capacity() == 0 || job.pages.size() != 1 || sheet.quantity != 1) return;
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
        prepareTransferLayout(last);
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
        if(result==null && p.sublimationBleed!=null)
            throw new IllegalArgumentException("Transfer including bleed: "+PrintCheck.size(p.width+2*p.print.bleed,p.height+2*p.print.bleed)
                    +". Available inside sheet margins: "+PrintCheck.size(p.print.width-p.print.left-p.print.right,p.print.height-p.print.top-p.print.bottom)
                    +". Check rotation and margins or choose larger paper in Print setup.");
        if(result==null)throw new IllegalArgumentException("The item does not fit this sheet.");
        return result;
    }
    static MediaPrintableArea requestedArea(Publication p,PrintService service,PrintRequestAttributeSet settings){
        return PrintMargins.requestedArea(p.print.width,p.print.height,service,settings,p.sublimationBleed!=null);
    }
    static void requireFits(Publication p,PageFormat page)throws PrinterException{
        requireFits(p,page,false);
    }
    static boolean needsBleedTrim(Publication p, PageFormat page) {
        if (p.sublimationBleed == null || p.pages.size() != 1 || p.print.quantity != 1
                || p.print.duplex || p.print.cutAndStack || !p.mergeRows.isEmpty()) return false;
        var area = requiredArea(p,false);
        return area.getWidth() > page.getImageableWidth()/POINTS_PER_MM + .001
                || area.getHeight() > page.getImageableHeight()/POINTS_PER_MM + .001;
    }
    private static void requireFits(Publication p,PageFormat page,boolean allowTrim)throws PrinterException{
        double scale=POINTS_PER_MM;
        if(Math.abs(page.getWidth()-p.print.width*scale)>2||Math.abs(page.getHeight()-p.print.height*scale)>2)
            throw new PrinterException("Printer paper differs from sheet setup. Choose the matching paper and preview again.");
        if (p.sublimationBleed != null) {
            Rectangle2D required = requiredArea(p, false);
            double trim = allowTrim && needsBleedTrim(p,page) ? 2*p.sublimationBleed : 0;
            double w = required.getWidth()-trim, h = required.getHeight()-trim;
            double availableW = page.getImageableWidth()/scale, availableH = page.getImageableHeight()/scale;
            if (w > availableW + .001 || h > availableH + .001)
                throw new PrinterException("The transfer needs "+PrintCheck.size(w,h)
                        +". This printer can print "+PrintCheck.size(availableW,availableH)
                        +". Choose smaller printer margins if supported, or use larger paper.");
        }
        // Preserve actual size. The printable can reposition a layout that fits
        // within the hardware area, without changing card dimensions or capacity.
    }
    static PrintCheck.Report mediaCheck(Publication p,PageFormat actual) throws PrinterException {
        requireFits(p,actual,true);
        double width=actual.getImageableWidth()/POINTS_PER_MM;
        double height=actual.getImageableHeight()/POINTS_PER_MM;
        Rectangle2D artwork=requiredArea(p,false), withMarks=requiredArea(p,true);
        java.util.List<String> warnings=java.util.List.of();
        if(needsBleedTrim(p,actual))
            warnings=java.util.List.of("The finished design fits at 100%. The printer will trim some or all of the bleed outside the red outline. Choose larger paper to keep the full bleed.");
        else if(artwork.getWidth()>width+.001||artwork.getHeight()>height+.001)
            warnings=java.util.List.of("Artwork may clip at actual size on this printer. Choose larger media or increase the sheet margins.");
        else if(withMarks.getWidth()>width+.001||withMarks.getHeight()>height+.001)
            warnings=java.util.List.of("Trim marks may clip on this printer. Choose larger media or increase the sheet margins.");
        else if (TransferPlacement.enabled(p)) {
            double x = pageOffsetX(withMarks, actual);
            double y = pageOffsetY(withMarks, actual);
            if (Math.abs(x) > .01 || Math.abs(y) > .01)
                warnings = java.util.List.of(String.format(java.util.Locale.ROOT,
                        "Printer margins will move the layout %.2f mm %s and %.2f mm %s. Cancel to reposition it in Preview.",
                        Math.abs(x), x < 0 ? "left" : "right", Math.abs(y), y < 0 ? "up" : "down"));
        }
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

    static Printable reviewedPrintable(Publication p, LastTransfer last, PageFormat reviewed) {
        return needsBleedTrim(p,reviewed) ? printable(p,true) : printable(p,last);
    }
    static Printable printable(Publication p){
        return printable(p,false);
    }
    private static Printable printable(Publication p,boolean allowTrim){
        // Keep a bounded cache of full-resolution assets across native raster bands.
        PublicationRenderer renderer=new PublicationRenderer(p,Integer.MAX_VALUE);int count=renderer.sheets();
        return new Printable(){
          public synchronized int print(Graphics graphics,PageFormat page,int index)throws PrinterException{
            if(index<0||index>=count)return Printable.NO_SUCH_PAGE;
            requireFits(p,page,allowTrim);
            Graphics2D draw=(Graphics2D)graphics.create();
            try{
                draw.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                draw.scale(POINTS_PER_MM,POINTS_PER_MM);
                Rectangle2D bounds=requiredArea(p);
                double width=page.getImageableWidth()/POINTS_PER_MM,height=page.getImageableHeight()/POINTS_PER_MM;
                // Prefer preserving cut marks, but prioritize full-size card artwork
                // when the external marks cannot fit inside the hardware margins.
                if(bounds.getWidth()>width||bounds.getHeight()>height)bounds=requiredArea(p,false);
                if(allowTrim && needsBleedTrim(p,page)){
                    // Center the excess bleed on each constrained axis, even for asymmetric hardware margins.
                    double w=Math.min(width,bounds.getWidth()), h=Math.min(height,bounds.getHeight());
                    bounds=new Rectangle2D.Double(bounds.getCenterX()-w/2,bounds.getCenterY()-h/2,w,h);
                }
                draw.translate(pageOffsetX(bounds,page), pageOffsetY(bounds,page));
                // Draw original assets/text into the driver's raster bands. A
                // separate 300-DPI sheet would discard detail before spooling.
                renderer.sheet(draw,index);
            }finally{draw.dispose();}
            return Printable.PAGE_EXISTS;
          }
        };
    }
    private static double pageOffsetX(Rectangle2D bounds, PageFormat page) {
        return fitOffset(bounds.getMinX(),bounds.getMaxX(),page.getImageableX()/POINTS_PER_MM,page.getImageableWidth()/POINTS_PER_MM);
    }
    private static double pageOffsetY(Rectangle2D bounds, PageFormat page) {
        return fitOffset(bounds.getMinY(),bounds.getMaxY(),page.getImageableY()/POINTS_PER_MM,page.getImageableHeight()/POINTS_PER_MM);
    }
    private static double fitOffset(double start,double end,double printableStart,double length){
        if(end-start>length+0.001)return 0;
        return Math.max(printableStart-start,Math.min(0,printableStart+length-end));
    }
}

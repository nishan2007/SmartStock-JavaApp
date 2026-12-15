package gy.deckers.studio;

import publishing.*;
import de.rototor.pdfbox.graphics2d.PdfBoxGraphics2D;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.pdmodel.interactive.viewerpreferences.PDViewerPreferences;
import java.awt.geom.Rectangle2D;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Physical banner geometry, bounded previews and disk-backed PDF content streams. */
final class BannerDocuments {
    static final double MAX_MM=1_000_000;
    static Publication create(double width,double height,String unit) {
        if(!Set.of("FT","IN","CM","MM").contains(unit))throw new IllegalArgumentException("Choose feet, inches, centimeters or millimeters.");
        Publication p=new Publication();p.title="Banner";p.template=true;p.displayUnit=unit;
        p.width=Publication.toMm(width,unit);p.height=Publication.toMm(height,unit);p.validate();return p;
    }
    static Path folder(){return Path.of(System.getProperty("user.home"),"template-library","banners");}
    static List<Path> files()throws IOException{return PublicationTemplateLibrary.files(List.of(folder()));}
    static void pdf(Publication source,Path target)throws IOException {
        pdf(source,target,0,source.pages.size()-1,false,Map.of());
    }
    static void pdf(Publication source,Path target,int first,int last,boolean trimGuide,Map<String,String> fields)throws IOException {
        long started=System.nanoTime();
        source.validate();PublicationPreflight.requireMergeData(source);
        boolean sublimation=source.sublimationBleed!=null;
        if(!sublimation&&!source.mergeRows.isEmpty())throw new IllegalArgumentException("Banner export uses template artwork. Clear merge records before exporting.");
        if(first<0||last<first||last>=source.pages.size())throw new IllegalArgumentException("Choose a valid page range.");
        float unit=(float)Math.max(1,Math.ceil(Math.max(source.width,source.height)/5080.));
        float width=(float)(source.width*72/25.4/unit),height=(float)(source.height*72/25.4/unit);
        Path temp=Files.createTempFile(target.toAbsolutePath().getParent(),"banner-",".pdf");
        try {
            try(PDDocument result=new PDDocument(MemoryUsageSetting.setupTempFileOnly())) {
                result.setVersion(1.6f);
                var renderer=new PublicationRenderer(source);
                if(sublimation){
                    var preferences=new PDViewerPreferences(new COSDictionary());
                    preferences.setPrintScaling(PDViewerPreferences.PRINT_SCALING.None);
                    result.getDocumentCatalog().setViewerPreferences(preferences);
                }
                for(int i=first;i<=last;i++) {
                    if(Thread.currentThread().isInterrupted())throw new IOException("Export cancelled.");
                    if(source.pages.get(i).reference)continue;
                    PDPage page=new PDPage(new PDRectangle(width,height));page.setUserUnit(unit);result.addPage(page);
                    if(sublimation){
                        float inset=(float)(source.sublimationBleed*72/25.4/unit);
                        page.setBleedBox(page.getMediaBox());
                        page.setTrimBox(new PDRectangle(inset,inset,width-2*inset,height-2*inset));
                    }
                    PdfBoxGraphics2D graphics=new PdfBoxGraphics2D(result,width,height);
                    graphics.scale(72/25.4/unit,72/25.4/unit);
                    try{
                        if(sublimation)graphics.clip(new Rectangle2D.Double(0,0,source.width,source.height));
                        renderer.page(graphics,i,fields);
                        if(trimGuide&&sublimation) {
                            if (source.mirrorTransfer) {
                                graphics.translate(source.width, 0);
                                graphics.scale(-1, 1);
                            }
                            SublimationSheet.paintTrim(graphics,source,.25f);
                        }
                    }finally{graphics.dispose();}
                    try(PDPageContentStream output=new PDPageContentStream(result,page)){output.drawForm(graphics.getXFormObject());}
                }
                if(result.getNumberOfPages()==0)throw new IOException("The template has no printable pages.");
                result.save(temp.toFile());
            }
            try{Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}catch(AtomicMoveNotSupportedException ex){Files.move(temp,target,StandardCopyOption.REPLACE_EXISTING);}
        }catch(RuntimeException ex){throw new IOException("Actual-size PDF export failed: "+ex.getMessage(),ex);}
        finally {
            Files.deleteIfExists(temp);
            System.getLogger(BannerDocuments.class.getName()).log(System.Logger.Level.INFO,
                    "Banner PDF total ms="+(System.nanoTime()-started)/1_000_000);
        }
    }
    private BannerDocuments(){}
}

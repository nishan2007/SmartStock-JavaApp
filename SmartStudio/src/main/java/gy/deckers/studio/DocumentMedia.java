package gy.deckers.studio;

import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.printing.PDFPrintable;
import org.apache.pdfbox.printing.Scaling;
import org.apache.pdfbox.rendering.PDFRenderer;
import javax.imageio.ImageIO;
import javax.print.attribute.HashPrintRequestAttributeSet;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.print.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.TimeUnit;
import static gy.deckers.studio.DocumentQueueFiles.*;

/** The queue never writes into the server's original. Conversions live beside the temporary copy. */
final class DocumentMedia {
    private DocumentMedia(){}
    record Preview(BufferedImage image,String text,int pages){}
    static boolean canPreviewTogether(List<Item> items){
        return items.size()>=2&&items.size()<=6&&items.stream().allMatch(i->i.image()&&!i.blocked())
            &&items.stream().mapToLong(Item::size).sum()<=64L*1024*1024;
    }
    /** Show a contact sheet before staff send a selection to a design. Decode one source at a time. */
    static Preview previewImages(List<Item> items,DocumentQueueFiles downloads)throws Exception{
        if(!canPreviewTogether(items))throw new IOException("Select up to six small images to preview together.");
        int columns=items.size()<=4?2:3,rows=(items.size()+columns-1)/columns;
        int width=1200/columns,height=columns==2?500:400;
        var sheet=new BufferedImage(columns*width,rows*height,BufferedImage.TYPE_INT_RGB);
        var g=sheet.createGraphics();
        try{
            g.setColor(StudioVisuals.SURFACE);g.fillRect(0,0,sheet.getWidth(),sheet.getHeight());
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setFont(StudioVisuals.font(Font.BOLD,28));
            for(int i=0;i<items.size();i++){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Cancelled.");
                var local=downloads.fetch(items.get(i),ignored->{});
                try{
                    var thumb=decode(raster(local),width);
                    int x=i%columns*width,y=i/columns*height;
                    var rect=SheetPreview.fit(width,height-56,thumb.getWidth(),thumb.getHeight());
                    g.drawImage(thumb,x+rect.x,y+rect.y,rect.width,rect.height,null);
                    var metrics=g.getFontMetrics();String label=local.item().name();
                    while(label.length()>4&&metrics.stringWidth(label)>width-34)
                        label=label.substring(0,label.offsetByCodePoints(label.length(),-2))+"…";
                    g.setColor(StudioVisuals.INK);
                    g.drawString(label,x+(width-metrics.stringWidth(label))/2,y+height-22);
                }finally{DocumentQueueFiles.release(local);}
            }
        }finally{g.dispose();}
        return new Preview(sheet,"",1);
    }
    static Preview preview(Local local,int page)throws Exception{
        Item item=local.item();
        if(item.image())return new Preview(decode(raster(local),1200),"",1);
        if(item.pdf()||item.word()){
            try(var pdf=pdf(local,false)){
                if(page<0||page>=pdf.getNumberOfPages())throw new IOException("Page unavailable.");
                var box=pdf.getPage(page).getCropBox();
                float scale=Math.min(2f,1200f/Math.max(1f,Math.max(box.getWidth(),box.getHeight())));
                var renderer=new PDFRenderer(pdf);renderer.setSubsamplingAllowed(true);
                return new Preview(renderer.renderImage(page,scale),"",pdf.getNumberOfPages());
            }
        }
        if(Set.of("txt","csv").contains(item.ext())){
            try(var in=Files.newInputStream(local.path())){
                return new Preview(null,new String(in.readNBytes(32768),java.nio.charset.StandardCharsets.UTF_8),1);
            }
        }
        return new Preview(null,"Open a working copy in a compatible application to view this format.",1);
    }
    private static PDDocument pdf(Local local,boolean printing)throws Exception{
        PDDocument pdf;
        if(local.item().word()){
            if(local.item().size()>publishing.PublicationFiles.MAX_BYTES)throw new IOException("Use an installed Word application for this large document.");
            try(var engine=new WordEngine(Files.readAllBytes(local.path()),local.item().ext().equals("doc"),events->{})){
                pdf=PDDocument.load(new ByteArrayInputStream(engine.request("pdf").data()),MemoryUsageSetting.setupTempFileOnly());
            }
        }else pdf=PDDocument.load(local.path().toFile(),MemoryUsageSetting.setupTempFileOnly());
        if(printing&&!pdf.getCurrentAccessPermission().canPrint()){
            pdf.close();throw new IOException("This PDF restricts printing. Open it in the PDF Editor.");
        }
        return pdf;
    }
    /** Image Studio's processor accepts the same 12 MP / 20 MiB limits as a local photo.
     * Resize only its working copy. Banner imports continue to use the original file. */
    static StudioImageFile.Loaded forImageStudio(Local local)throws Exception{
        Path path=raster(local);
        if(Files.size(path)<=StudioImageFile.PHOTO_MAX_BYTES){
            try{return StudioImageFile.load(path);}catch(IOException large){ /* Try a sampled working copy. */ }
        }
        for(int edge:new int[]{3400,2350}){
            BufferedImage image=decode(path,edge);
            var bytes=new ByteArrayOutputStream();
            if(!ImageIO.write(image,"png",bytes)||bytes.size()>StudioImageFile.PHOTO_MAX_BYTES)continue;
            byte[] png=bytes.toByteArray();
            StudioImageFile.validatePhoto(png);
            return new StudioImageFile.Loaded(png,image,local.item().name());
        }
        throw new IOException("Use Open with app to resize this photo for Image Studio.");
    }
    static List<StudioImageFile.Loaded> artwork(List<Local> originals,boolean encoded)throws Exception{
        List<StudioImageFile.Loaded> result=new ArrayList<>();
        long budget=Math.min(Runtime.getRuntime().maxMemory()/3,512L*1024*1024);
        for(var local:originals){
            if(!local.item().image())throw new IOException("Select image files to send to this workspace.");
            Path path=raster(local);
            long size=Files.size(path);
            if(!encoded&&(size>budget||size>256L*1024*1024))throw new IOException("Insert fewer or smaller images at a time.");
            StudioImageFile.Loaded loaded;
            if(encoded){
                // Keep disk-backed originals in the expiring queue cache until a project embeds them.
                try(var input=ImageIO.createImageInputStream(path.toFile())){
                    var readers=ImageIO.getImageReaders(input);
                    if(!readers.hasNext())throw new IOException("This image cannot be decoded.");
                    var reader=readers.next();
                    try{
                        reader.setInput(input);
                        int width=reader.getWidth(0),height=reader.getHeight(0);
                        loaded=new StudioImageFile.Loaded(null,decode(path,1024),local.item().name(),width,height,path);
                    }finally{reader.dispose();}
                }
            }
            else{
                BufferedImage image=decode(path,0);
                loaded=new StudioImageFile.Loaded(Files.readAllBytes(path),image,local.item().name());
            }
            budget-=(encoded?0:size)+4L*loaded.image().getWidth()*loaded.image().getHeight();
            if(budget<0)throw new IOException("Insert fewer images at a time.");
            result.add(loaded);
        }
        return result;
    }
    static BufferedImage decode(Path path,int maxEdge)throws IOException{
        try(var input=ImageIO.createImageInputStream(path.toFile())){
            var readers=ImageIO.getImageReaders(input);
            if(!readers.hasNext())throw new IOException("No image codec is installed for this file. Use Open with app.");
            var reader=readers.next();
            try{
                reader.setInput(input);
                int w=reader.getWidth(0),h=reader.getHeight(0);
                if(w<=0||h<=0||(long)w*h>100_000_000L||maxEdge==0&&(long)w*h>Runtime.getRuntime().maxMemory()/12)
                    throw new IOException("This image is too large to decode. Save a copy or open it with an installed editor.");
                int step=maxEdge>0?Math.max(1,(int)Math.ceil((double)Math.max(w,h)/maxEdge)):1;
                var params=reader.getDefaultReadParam();params.setSourceSubsampling(step,step,0,0);
                return reader.read(0,params);
            }finally{reader.dispose();}
        }
    }
    static Path raster(Local local)throws Exception{
        String ext=local.item().ext();
        if(Set.of("jpeg","jpg","png").contains(ext))return local.path();
        Path converted=local.path().resolveSibling("converted.png");
        if(Files.isRegularFile(converted))return converted;
        if(Set.of("heic","heif","webp").contains(ext))nativeImage(local.path(),converted);
        else if(!ImageIO.write(decode(local.path(),0),"png",converted.toFile()))throw new IOException("Unable to convert the image.");
        return converted;
    }
    // Use installed system codecs. Customer-controlled paths are separate arguments or environment values.
    private static void nativeImage(Path input,Path output)throws Exception{
        String os=System.getProperty("os.name","").toLowerCase(Locale.ROOT);
        ProcessBuilder command;
        if(os.contains("mac")){
            command=new ProcessBuilder("/usr/bin/sips","-s","format","png",input.toAbsolutePath().toString(),"--out",output.toAbsolutePath().toString());
        }else if(os.contains("win")){
            Path shell=Path.of(System.getenv("SystemRoot"),"System32","WindowsPowerShell","v1.0","powershell.exe");
            String decode="""
                $ErrorActionPreference='Stop'
                Add-Type -AssemblyName PresentationCore
                $bitmap=[System.Windows.Media.Imaging.BitmapFrame]::Create([Uri]::new($env:STUDIO_HEIF_SOURCE))
                if([long]$bitmap.PixelWidth*$bitmap.PixelHeight -gt 100000000){throw 'Image too large'}
                $png=New-Object System.Windows.Media.Imaging.PngBitmapEncoder
                $png.Frames.Add($bitmap)
                $file=[IO.File]::OpenWrite($env:STUDIO_HEIF_PNG)
                try{$png.Save($file)}finally{$file.Dispose()}
                """;
            command=new ProcessBuilder(shell.toString(),"-NoProfile","-NonInteractive","-Command",decode);
            command.environment().put("STUDIO_HEIF_SOURCE",input.toAbsolutePath().toString());
            command.environment().put("STUDIO_HEIF_PNG",output.toAbsolutePath().toString());
        }else throw new IOException("Use a compatible installed image application.");
        var process=command.redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try{
            if(!process.waitFor(60,TimeUnit.SECONDS)||process.exitValue()!=0||!Files.isRegularFile(output))
                throw new IOException("Image conversion failed. Check the HEIF or WebP codec, or use Open with app.");
        }finally{if(process.isAlive())process.destroyForcibly();}
    }

    /** One printable book, one print dialog, preserving selection order across different file types. */
    static final class PrintSet implements AutoCloseable {
        private final List<PDDocument> documents=new ArrayList<>();
        private final List<Printable> pages=new ArrayList<>();
        private Path last;
        private BufferedImage image;
        void add(Local local)throws Exception{
            if(local.item().image()){
                Path path=raster(local);
                decode(path,256);
                pages.add((g,page,n)->{
                    try{
                        if(!path.equals(last)){image=decode(path,0);last=path;}
                        return StudioPrinting.printable(image,0,0).print(g,page,0);
                    }catch(IOException e){throw new PrinterException(e.getMessage());}
                });
            }else if(local.item().pdf()||local.item().word()){
                var file=pdf(local,true);documents.add(file);
                PDFPrintable printable=new PDFPrintable(file,Scaling.SHRINK_TO_FIT);
                for(int i=0;i<file.getNumberOfPages();i++){
                    int pageIndex=i;
                    pages.add((g,format,n)->printable.print(g,format,pageIndex));
                }
            }else throw new IOException("Open this format in its installed application to print.");
        }
        Book book(PageFormat format){
            var book=new Book();for(var page:pages)book.append(page,format);return book;
        }
        void print()throws Exception{
            if(pages.isEmpty())throw new IOException("No printable pages.");
            var job=PrinterJob.getPrinterJob();
            job.setJobName("Deckers document queue");
            var settings=new HashPrintRequestAttributeSet();PrintMargins.apply(job,settings);
            job.setPageable(book(job.getPageFormat(settings)));
            boolean[] accepted={false};
            javax.swing.SwingUtilities.invokeAndWait(()->accepted[0]=job.printDialog(settings));
            if(accepted[0]){
                PrintMargins.apply(job,settings);
                job.setPageable(book(job.getPageFormat(settings)));job.print(settings);
            }else throw new java.util.concurrent.CancellationException("Printing cancelled.");
        }
        public void close(){
            for(var pdf:documents)try{pdf.close();}catch(IOException ignored){}
            pages.clear();documents.clear();image=null;last=null;
        }
    }
}

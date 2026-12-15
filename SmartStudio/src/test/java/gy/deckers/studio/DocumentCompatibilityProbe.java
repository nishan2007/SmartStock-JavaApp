package gy.deckers.studio;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static java.nio.charset.StandardCharsets.UTF_8;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.*;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.*;

/** Installed-image compatibility probes. All fixtures are synthetic and generated on this host. */
public final class DocumentCompatibilityProbe {
    private static void require(boolean valid,String reason){
        if(!valid)throw new AssertionError(reason);
    }
    private static void type(WordEngine editor,String text)throws Exception{
        editor.request("key","args",text.codePoints().mapToObj(c->new int[]{c,0}).toList());
    }
    private static String page(PDDocument pdf,int number)throws IOException{
        var reader=new PDFTextStripper();
        reader.setStartPage(number);
        reader.setEndPage(number);
        return reader.getText(pdf).replaceAll("\\s+"," ").strip();
    }
    private static int[] ink(PDFRenderer renderer,int page)throws Exception{
        var image=renderer.renderImageWithDPI(page,72);
        int left=image.getWidth(),top=image.getHeight(),right=-1,bottom=-1;
        for(int y=0;y<image.getHeight();y++)for(int x=0;x<image.getWidth();x++){
            if((image.getRGB(x,y)&255)>180)continue;
            left=Math.min(left,x);top=Math.min(top,y);
            right=Math.max(right,x);bottom=Math.max(bottom,y);
        }
        require(right>=left&&bottom>=top,"No visible text on page "+(page+1));
        return new int[]{left,top,right,bottom};
    }
    private static void samePages(byte[] reference,byte[] result,String label)throws Exception{
        try(var a=PDDocument.load(reference);var b=PDDocument.load(result)){
            require(a.getNumberOfPages()==b.getNumberOfPages(),label+" page count differs");
            var left=new PDFRenderer(a);
            var right=new PDFRenderer(b);
            for(int n=1;n<=a.getNumberOfPages();n++){
                var expected=a.getPage(n-1).getMediaBox();
                var actual=b.getPage(n-1).getMediaBox();
                require(Math.abs(expected.getWidth()-actual.getWidth())<1.5&&
                        Math.abs(expected.getHeight()-actual.getHeight())<1.5,label+" paper size on page "+n);
                String before=page(a,n),after=page(b,n);
                require(!before.isEmpty()&&before.equals(after),label+" text on page "+n+" ["+before+"] vs ["+after+"]");
                int[] original=ink(left,n-1),copy=ink(right,n-1);
                for(int i=0;i<4;i++)require(Math.abs(original[i]-copy[i])<=6,
                        label+" visible bounds on page "+n+" "+Arrays.toString(original)+" vs "+Arrays.toString(copy));
            }
        }
    }
    private static byte[] roundTrip(Path folder,String name,WordEngine editor)throws Exception{
        byte[] preview=editor.request("pdf").data();
        byte[] bytes=editor.request("docx").data();
        Files.write(folder.resolve(name+".docx"),bytes,StandardOpenOption.CREATE_NEW);
        Files.write(folder.resolve(name+"-studio.pdf"),preview,StandardOpenOption.CREATE_NEW);
        try(var again=new WordEngine(bytes,false,e->{})){
            samePages(preview,again.request("pdf").data(),name);
        }
        return bytes;
    }

    private static void letter(Path folder)throws Exception{
        String html;
        try(var writer=new WordEngine(null,false,e->{})){
            writer.request("command","name","Bold");
            type(writer,"Order summary");
            writer.request("command","name","SelectAll");
            var copy=writer.request("copy").header();
            require(copy.get("text").getAsString().strip().equals("Order summary"),"Copy text");
            html=copy.get("html").getAsString();
            require(!html.isBlank(),"Copy formatting");
        }
        try(var writer=new WordEngine(null,false,e->{})){
            writer.request("paste","mime","text/html","data",Base64.getEncoder().encodeToString(html.getBytes(UTF_8)));
            writer.request("command","name","GoToEndOfDoc");
            writer.request("command","name","InsertPagebreak");
            type(writer,"Delivery reference");
            writer.request("command","name","Undo");
            try(var undone=PDDocument.load(writer.request("pdf").data())){
                require(undone.getNumberOfPages()==2&&!page(undone,2).contains("Delivery reference"),"Undo after page break");
            }
            writer.request("command","name","Redo");
            try(var current=PDDocument.load(writer.request("pdf").data())){
                require(current.getNumberOfPages()==2&&page(current,1).equals("Order summary")&&
                        page(current,2).equals("Delivery reference"),"Redo across pages");
            }
            byte[] bytes=roundTrip(folder,"Letter",writer);
            try(var word=new XWPFDocument(new ByteArrayInputStream(bytes))){
                require(word.getParagraphs().stream().flatMap(p->p.getRuns().stream())
                        .anyMatch(run->run.isBold()&&run.text().contains("Order summary")),"Bold clipboard text lost");
            }
        }
        System.out.println("PASS formatted clipboard, page break, undo, redo and reopen");
    }

    private static void legacy(Path folder)throws Exception{
        Path converter=WordEngine.runtime().resolve("soffice.com");
        var process=new ProcessBuilder(converter.toString(),"-env:UserInstallation="+folder.resolve("conversion").toUri(),
                "--headless","--norestore","--convert-to","doc:MS Word 97","--outdir",folder.toString(),
                folder.resolve("Letter.docx").toString()).redirectErrorStream(true).redirectOutput(folder.resolve("conversion.log").toFile()).start();
        if(!process.waitFor(60,TimeUnit.SECONDS)){
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            throw new IOException("Legacy fixture generation timed out");
        }
        require(process.exitValue()==0,"Legacy conversion failed");
        Path file=folder.resolve("Letter.doc");
        byte[] bytes=Files.readAllBytes(file);
        require(HexFormat.of().formatHex(bytes,0,8).equals("d0cf11e0a1b11ae1"),"Not a binary DOC");
        try(var editor=new WordEngine(bytes,true,e->{})){
            samePages(Files.readAllBytes(folder.resolve("Letter-studio.pdf")),editor.request("pdf").data(),"Binary import");
            editor.request("replace","search","Delivery reference","text","Edited after DOC import");
            roundTrip(folder,"Imported",editor);
        }
        try(var printed=PDDocument.load(folder.resolve("Imported-studio.pdf").toFile())){
            require(page(printed,2).equals("Edited after DOC import"),"Legacy second page edit");
        }
        require(Arrays.equals(bytes,Files.readAllBytes(file)),"Source DOC changed");
        System.out.println("PASS binary DOC import, editable copy, original unchanged");
    }

    private static void dimensions(CTSectPr section,boolean landscape){
        var size=section.addNewPgSz();
        size.setW(java.math.BigInteger.valueOf(landscape?16838:12240));
        size.setH(java.math.BigInteger.valueOf(landscape?11906:15840));
        size.setOrient(landscape?STPageOrientation.LANDSCAPE:STPageOrientation.PORTRAIT);
    }
    private static void sections(Path folder,int count)throws Exception{
        var source=new ByteArrayOutputStream();
        try(var doc=new XWPFDocument()){
            for(int n=1;n<=count;n++){
                var p=doc.createParagraph();
                var run=p.createRun();
                run.setFontFamily("Arial");
                run.setFontSize(12);
                run.setText("Section "+n+" of "+count);
                var section=n<count?p.getCTP().addNewPPr().addNewSectPr():doc.getDocument().getBody().addNewSectPr();
                dimensions(section,n%2==0);
            }
            doc.write(source);
        }
        try(var writer=new WordEngine(source.toByteArray(),false,e->{})){
            writer.request("replace","search","Section "+count+" of "+count,"text","Revised final section");
            roundTrip(folder,"Sections",writer);
            var info=writer.request("page").header();
            int height=info.get("height").getAsInt();
            int width=info.get("width").getAsInt();
            var pageList=info.get("pages").getAsString().split(";");
            require(pageList.length==count,"Canvas page count "+pageList.length);
            var last=pageList[count-1].strip().split(", *");
            var tile=writer.render(0,Integer.parseInt(last[1]),width,height/count,720,540);
            require(Arrays.stream(tile.getRGB(0,0,720,540,null,0,720)).distinct().count()>8,"Blank last-page tile");
        }
        try(var preview=PDDocument.load(folder.resolve("Sections-studio.pdf").toFile())){
            require(preview.getNumberOfPages()==count,"Unexpected total pages "+preview.getNumberOfPages());
            for(int n=1;n<=count;n++){
                var box=preview.getPage(n-1).getMediaBox();
                require(Math.abs(box.getWidth()-(n%2==0?842:612))<1&&Math.abs(box.getHeight()-(n%2==0?595:792))<1,
                        "Orientation or media changed on page "+n);
                require(page(preview,n).equals(n==count?"Revised final section":"Section "+n+" of "+count),"Section text "+n);
            }
        }
        System.out.println("PASS "+count+" sections, alternating Letter and landscape A4, last-page edit and tile");
    }

    public static void main(String[] args)throws Exception{
        var folder=Path.of(args[0]);
        require(WordEngine.runtime().equals(Path.of(System.getProperty("java.home")).resolveSibling("documents/program")),
                "The check requires a bundled engine");
        if(args.length==3&&args[1].equals("compare")){
            boolean word=args[2].equals("word");
            Path other=word?folder:Path.of(args[2]);
            for(String name:List.of("Letter","Imported","Sections")){
                samePages(Files.readAllBytes(folder.resolve(name+"-studio.pdf")),
                        Files.readAllBytes(other.resolve(name+(word?"-word.pdf":"-studio.pdf"))),name);
            }
            System.out.println("PASS "+(word?"Word":"Second installation")+" PDF page text, count, dimensions and visible bounds");
            return;
        }
        letter(folder);
        legacy(folder);
        sections(folder,32);
    }
}

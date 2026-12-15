package gy.deckers.studio;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;

class WordEngineTest {
    @Test void currentEditsReachBothPrintedPagesOnCommonPaperSizes()throws Exception{
        assumeTrue(Files.exists(WordEngine.runtime().resolve("python.exe")));
        try(var engine=new WordEngine(null,false,events->{})){
            engine.request("key","args","First page".chars().mapToObj(c->new int[]{c,0}).toList());
            engine.request("command","name","InsertPagebreak");
            engine.request("key","args","Second page".chars().mapToObj(c->new int[]{c,0}).toList());
            for(int[] paper:new int[][]{{21590,27940},{21590,35560},{21000,29700},{29700,21000}}){
                engine.request("applyLayout","args",Map.of("Width",paper[0],"Height",paper[1],"LeftMargin",1500,
                        "RightMargin",1500,"TopMargin",1800,"BottomMargin",1800,"columns",1));
                try(var pdf=PDDocument.load(engine.request("pdf").data())){
                    var printable=new org.apache.pdfbox.printing.PDFPageable(pdf);
                    assertEquals(2,printable.getNumberOfPages());
                    assertTrue(new PDFTextStripper().getText(pdf).contains("Second page"));
                    for(int i=0;i<2;i++){
                        var format=printable.getPageFormat(i);
                        assertEquals(paper[0]*72.0/2540,format.getWidth(),1);
                        assertEquals(paper[1]*72.0/2540,format.getHeight(),1);
                        var image=new BufferedImage((int)format.getWidth(),(int)format.getHeight(),BufferedImage.TYPE_INT_RGB);
                        var graphics=image.createGraphics();
                        try{
                            graphics.setColor(java.awt.Color.WHITE);graphics.fillRect(0,0,image.getWidth(),image.getHeight());
                            assertEquals(java.awt.print.Printable.PAGE_EXISTS,printable.getPrintable(i).print(graphics,format,i));
                        }finally{graphics.dispose();}
                        assertTrue(Arrays.stream(((java.awt.image.DataBufferInt)image.getRaster().getDataBuffer()).getData())
                                .anyMatch(pixel->(pixel&0xffffff)!=0xffffff));
                    }
                }
            }
        }
    }
    @Test void insertedPictureAndTableRemainEditable()throws Exception{
        assumeTrue(Files.exists(WordEngine.runtime().resolve("python.exe")));
        byte[] saved;
        try(var engine=new WordEngine(null,false,events->{})){
            engine.request("paste","mime","image/png","data",
                    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
            String image=engine.request("images").header().getAsJsonArray("names").get(0).getAsString();
            engine.request("imageFormat","image",image,"args",Map.of("width",2400,"height",2000,"left",0,"top",0,"right",0,"bottom",0));
            engine.request("key","args",new int[][]{{0,1281},{0,1280}});
            engine.request("command","name","InsertTable","args",Map.of("Rows",Map.of("type","short","value","2"),
                    "Columns",Map.of("type","short","value","3")));
            engine.request("cell","colour",65535,"border",0,"weight",22);
            engine.request("key","args",new int[][]{{65,0}});
            saved=engine.request("docx").data();
        }
        try(var word=new XWPFDocument(new ByteArrayInputStream(saved))){
            assertEquals(1,word.getAllPictures().size());
            var table=word.getTables().get(0);
            assertEquals(2,table.getRows().size());
            assertEquals(3,table.getRow(0).getTableCells().size());
            assertEquals("A",table.getRow(0).getCell(0).getText().strip());
        }
        try(var editor=new WordEngine(saved,false,events->{})){
            String image=editor.request("images").header().getAsJsonArray("names").get(0).getAsString();
            assertEquals(2400,editor.request("imageInfo","image",image).header().get("width").getAsInt(),5);
        }
    }
    @Test void immediateSaveAndPageSettingsSurviveReopen()throws Exception{
        assumeTrue(Files.exists(WordEngine.runtime().resolve("python.exe")));
        byte[] saved;
        try(var engine=new WordEngine(null,false,events->{})){
            engine.request("applyLayout","args",Map.of("Width",21000,"Height",29700,"LeftMargin",1500,
                    "RightMargin",1500,"TopMargin",1800,"BottomMargin",1800,"columns",2));
            engine.request("key","args","wrd".chars().mapToObj(c->new int[]{c,0}).toList());
            var spell=engine.request("spell").header();
            assertFalse(spell.get("valid").getAsBoolean());
            assertTrue(spell.getAsJsonArray("suggestions").size()>0);
            engine.request("replace","search","wrd","text","letter");
            engine.request("command","name","SelectAll");
            engine.request("key","args","An immediate save".chars().mapToObj(c->new int[]{c,0}).toList());
            saved=engine.request("docx").data();
        }
        try(var reader=new WordEngine(saved,false,events->{})){
            var layout=reader.request("layout").header();
            assertEquals(2,layout.get("columns").getAsInt());
            assertEquals(21000,layout.get("Width").getAsInt(),3);
            assertEquals(3,reader.request("stats").header().get("words").getAsInt());
            reader.request("command","name","SelectAll");
            assertEquals("An immediate save",reader.request("selection").header().get("text").getAsString().strip());
        }
    }
    @Test void renderTypeSaveAndReopen() throws Exception {
        assumeTrue(Files.exists(WordEngine.runtime().resolve("python.exe")));
        byte[] bytes;
        try(var engine = new WordEngine(null,false,events->{})) {
            assertTrue(engine.initial().get("height").getAsInt()>10000);
            engine.request("command","name","Bold");
            engine.request("key","args","SmartStudio letter".chars().mapToObj(c->new int[]{c,0}).toList());
            var preview=engine.render(0,0,12808,16408,640,820);
            assertTrue(Arrays.stream(preview.getRGB(0,0,640,820,null,0,640)).distinct().count()>10);
            bytes=engine.request("docx").data();
            try(var word=new XWPFDocument(new ByteArrayInputStream(bytes))) {
                assertEquals("SmartStudio letter",word.getParagraphs().get(0).getText());
                assertTrue(word.getParagraphs().get(0).getRuns().get(0).isBold());
            }
        }
        try(var engine = new WordEngine(bytes,false,events->{})) {
            engine.request("command","name","SelectAll");
            engine.request("page");
            assertTrue(engine.request("selection").header().get("text").getAsString().contains("SmartStudio letter"));
            try(var pdf=PDDocument.load(engine.request("pdf").data())) {
                assertEquals(1,pdf.getNumberOfPages());
                assertTrue(new PDFTextStripper().getText(pdf).contains("SmartStudio letter"));
            }
        }
    }
}

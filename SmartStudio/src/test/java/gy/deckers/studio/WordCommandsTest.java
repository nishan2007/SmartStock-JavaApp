package gy.deckers.studio;

import java.io.*;
import java.nio.file.Files;
import java.util.Map;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class WordCommandsTest {
    private WordEngine writer;
    @BeforeEach void start()throws Exception{
        Assumptions.assumeTrue(Files.exists(WordEngine.runtime().resolve("python.exe")));
        writer=new WordEngine(null,false,e->{});
    }
    @AfterEach void stop(){if(writer!=null)writer.close();}
    private void type(String value)throws Exception{
        writer.request("key","args",value.chars().mapToObj(c->new int[]{c,0}).toList());
    }
    private void command(String name)throws Exception{writer.request("command","name",name);}
    private void property(String command,String key,String type,String value)throws Exception{
        writer.request("command","name",command,"args",Map.of(key,Map.of("type",type,"value",value)));
    }
    private XWPFDocument saved()throws Exception{
        return new XWPFDocument(new ByteArrayInputStream(writer.request("docx").data()));
    }
    @Test void homeFormattingReachesTheWordFile()throws Exception{
        type("A formatted line");
        command("SelectAll");
        property("CharFontName","CharFontName.FamilyName","string","Arial");
        property("FontHeight","FontHeight.Height","float","18");
        property("Color","Color","long","1122867");
        property("CharBackColor","CharBackColor","long","16776960");
        command("Italic");
        command("Underline");
        command("Strikeout");
        command("CenterPara");
        command("SpacePara2");
        writer.request("paragraph","args",Map.of("before",200,"after",300,"indent",450,"tab",2000));
        try(var doc=saved()){
            var line=doc.getParagraphs().get(0);
            var run=line.getRuns().stream().filter(r->r.text().contains("formatted")).findFirst().orElseThrow();
            assertAll(
                ()->assertEquals("Arial",run.getFontFamily()),
                ()->assertEquals(18.0,run.getFontSizeAsDouble()),
                ()->assertEquals("112233",run.getColor()),
                ()->assertTrue(run.isItalic(),"Italic"),
                ()->assertNotEquals(UnderlinePatterns.NONE,run.getUnderline()),
                ()->assertTrue(run.isStrikeThrough(),"Strike"),
                ()->assertEquals(ParagraphAlignment.CENTER,line.getAlignment()),
                ()->assertEquals(2.0,line.getSpacingBetween(),0.01),
                ()->assertEquals(113,line.getSpacingBefore(),2),
                ()->assertEquals(170,line.getSpacingAfter(),2),
                ()->assertEquals(255,line.getIndentationFirstLine(),2),
                ()->assertTrue(line.getCTP().xmlText().contains("w:tab"),"Tab"),
                ()->assertTrue(run.getCTR().xmlText().matches("(?is).*(FFFF00|yellow).*"),"Highlight"));
        }
    }
    @Test void linkAndPageFurnitureSurviveReopen()throws Exception{
        writer.request("hyperlink","url","https://example.org/","text","Order details");
        command("InsertPagebreak");
        type("Delivery");
        writer.request("header");
        type("Company heading");
        writer.request("footer");
        type("Sheet ");
        command("InsertPageNumberField");
        byte[] saved=writer.request("docx").data();
        try(var doc=new XWPFDocument(new ByteArrayInputStream(saved))){
            assertTrue(doc.getHeaderList().stream().anyMatch(h->h.getText().contains("Company heading")),"Header");
            assertTrue(doc.getFooterList().stream().anyMatch(f->f.getText().contains("Sheet")),"Footer");
            assertTrue(java.util.Arrays.stream(doc.getHyperlinks()).anyMatch(link->"https://example.org/".equals(link.getURL())),"Hyperlink");
        }
        try(var reopened=new WordEngine(saved,false,e->{});
            var preview=PDDocument.load(reopened.request("pdf").data())){
            var text=new PDFTextStripper().getText(preview);
            assertEquals(2,preview.getNumberOfPages(),text);
            assertTrue(text.contains("Sheet 1")&&text.contains("Sheet 2"),text);
            assertTrue(text.contains("Delivery")&&text.contains("Order details"),text);
        }
    }
    @Test void tableRowAndColumnOperationsAffectTheSavedGrid()throws Exception{
        writer.request("command","name","InsertTable","args",Map.of("Rows",Map.of("type","short","value","2"),
                "Columns",Map.of("type","short","value","2")));
        command("InsertRowsAfter");
        command("InsertColumnsAfter");
        try(var doc=saved()){
            var grid=doc.getTables().get(0);
            assertEquals(3,grid.getRows().size());
            assertEquals(3,grid.getRow(0).getTableCells().size());
        }
        command("DeleteRows");
        command("DeleteColumns");
        try(var doc=saved()){
            var grid=doc.getTables().get(0);
            assertEquals(2,grid.getRows().size());
            assertEquals(2,grid.getRow(0).getTableCells().size());
        }
    }
}

package gy.deckers.studio;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import publishing.Publication;
import publishing.PublicationLargeFiles;
import publishing.SheetLayout;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.print.PageFormat;
import java.awt.print.Printable;
import java.awt.print.PrinterException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import javax.swing.SwingUtilities;

import static org.junit.jupiter.api.Assertions.*;

class DesignSpaceOutputTest {
    @TempDir Path folder;

    @Test void blankWorkspaceStartsAtLetterSizeWithNameField() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var editor=BusinessCardsPanel.designSpace();
            var job=editor.output();
            assertEquals("ACTUAL",job.designSpaceOutput);
            assertEquals(215.9,job.width);
            assertEquals(279.4,job.height);
            assertEquals(List.of("name"),job.mergeColumns);
            assertTrue(job.pages.get(0).objects.isEmpty());
            assertEquals(1,new DesignSpaceOutput(job,2048).count());
            editor.resetDesignSpace();
            assertTrue(editor.output().mergeRows.isEmpty());
        });
    }

    @Test void thirteenNamesFillOneSheetAndCarryOverToTheNext() throws Exception {
        var job=job("PACKED",88.9,50.8);
        job.print.width=215.9; job.print.height=279.4;
        job.print.top=job.print.bottom=job.print.left=job.print.right=6.35;
        job.print.gapX=job.print.gapY=0;
        job.print.mixPages=true;
        IntStream.rangeClosed(1,13).forEach(i->job.mergeRows.add(Map.of("name","Guest "+i,"quantity","")));
        assertEquals(12,SheetLayout.pack(job.width,job.height,job.print).capacity());
        var output=new DesignSpaceOutput(job,2048);
        assertEquals(2,output.count());
        var last=job.copy();
        last.mergeRows.removeIf(row->!row.get("name").equals("Guest 13"));
        assertPixels(new DesignSpaceOutput(last,2048).preview(0),output.preview(1));

        var pdf=folder.resolve("names.pdf");
        output.export(pdf,0,1);
        try(var document=PDDocument.load(pdf.toFile())){
            assertEquals(2,document.getNumberOfPages());
            assertEquals(612,document.getPage(1).getMediaBox().getWidth(),.001);
            assertEquals(792,document.getPage(1).getMediaBox().getHeight(),.001);
            var render=new PDFRenderer(document);
            assertNotEquals(ink(render.renderImage(0)),ink(render.renderImage(1)));
        }

        var media=job.copy();media.width=job.print.width;media.height=job.print.height;
        PageFormat page=BannerPrinting.format(media);
        var print=new BufferedImage(612,792,BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics=print.createGraphics();
        try{
            assertEquals(Printable.PAGE_EXISTS,output.printable().print(graphics,page,1));
            assertEquals(Printable.NO_SUCH_PAGE,output.printable().print(graphics,page,2));
            media.width=210;media.height=297;
            assertThrows(PrinterException.class,()->output.printable().print(graphics,BannerPrinting.format(media),1));
        }finally{graphics.dispose();}
    }

    @Test void largeCustomPagesKeepDimensionsAndMergeOrderAfterPortableReopen() throws Exception {
        var job=job("LARGE",6096,914.4);
        job.mergeRows.addAll(List.of(Map.of("name","Amélie","quantity","2"),Map.of("name","Ari")));
        var file=folder.resolve("banner.sspub");
        PublicationLargeFiles.write(file,job);
        var reopened=PublicationLargeFiles.read(file,folder.resolve("assets"));
        assertEquals("LARGE",reopened.designSpaceOutput);
        var plan=new DesignSpaceOutput(reopened,2048);
        assertEquals(3,plan.count());
        assertEquals("Amélie",plan.record(0).get("name"));
        assertEquals("Amélie",plan.record(1).get("name"));
        assertEquals("Ari",plan.record(2).get("name"));
        var pdf=folder.resolve("wide.pdf");
        plan.export(pdf,0,2);
        try(var doc=PDDocument.load(pdf.toFile())){
            assertEquals(3,doc.getNumberOfPages());
            var page=doc.getPage(2);
            assertEquals(17280,page.getMediaBox().getWidth()*page.getUserUnit(),.01);
            assertEquals(2592,page.getMediaBox().getHeight()*page.getUserUnit(),.01);
        }
    }

    @Test void mergeTextShrinksOnlyForRecordsThatOverflow() throws Exception {
        var job=job("ACTUAL",120,75);
        var plan=new DesignSpaceOutput(job,2048);
        assertThrows(IllegalArgumentException.class,plan::check);
        var text=job.pages.get(0).objects.get(0);
        text.width=23;
        text.height=9;
        text.fontSize=14;
        job.mergeRows.add(Map.of("name","Ari"));
        job.mergeRows.add(Map.of("name","A very long name that cannot fit on one line"));

        var literal=job.copy();
        literal.mergeRows.clear();
        literal.pages.get(0).objects.get(0).text="Ari";
        var merged=new DesignSpaceOutput(job,2048);
        assertTrue(merged.check().warnings().isEmpty());
        assertPixels(new DesignSpaceOutput(literal,2048).preview(0),merged.preview(0));
        assertTrue(ink(merged.preview(1))>0);
        assertEquals(14,text.fontSize);

        literal.pages.get(0).objects.get(0).text=job.mergeRows.get(1).get("name");
        assertFalse(new DesignSpaceOutput(literal,2048).check().warnings().isEmpty());

        var pdf=folder.resolve("actual.pdf");
        merged.export(pdf,0,1);
        try(var doc=PDDocument.load(pdf.toFile())){
            assertEquals(2,doc.getNumberOfPages());
            assertTrue(ink(new PDFRenderer(doc).renderImage(1))>0);
            assertEquals(120,doc.getPage(0).getMediaBox().getWidth()*25.4/72,.01);
            assertEquals(75,doc.getPage(0).getMediaBox().getHeight()*25.4/72,.01);
        }
    }

    @Test void switchingToolsKeepsTheCurrentDesignSpaceJob() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(java.awt.GraphicsEnvironment.isHeadless());
        SwingUtilities.invokeAndWait(() -> {
            var app=new SmartStudio(false);
            try {
                chooseDesignSpace(app,"Cancel");
                chooseDesignSpace(app,"New template");
                var field=SmartStudio.class.getDeclaredField("designSpace");
                field.setAccessible(true);
                var editor=(BusinessCardsPanel)field.get(app);
                assertTrue(editor.isVisible());
                editor.resizeTemplate(120,75,false);
                button(app,"Workspaces").doClick(0);
                chooseDesignSpace(app,"Cancel");
                assertFalse(editor.isVisible());
                assertEquals(120,editor.output().width);
                button(app,"PDF Editor").doClick(0);
                assertFalse(editor.isVisible());
                var back=button(app,"Return to Design Space");
                assertTrue(back.isVisible());
                back.doClick(0);
                assertTrue(editor.isVisible());
                assertEquals(120,editor.output().width);
            } catch (ReflectiveOperationException ex) {
                throw new AssertionError(ex);
            } finally {
                app.dispose();
            }
        });
    }

    private static void chooseDesignSpace(SmartStudio app,String action){
        boolean[] clicked={false};
        SwingUtilities.invokeLater(()->{
            for(var window:java.awt.Window.getWindows()){
                if(window instanceof javax.swing.JDialog dialog && dialog.isShowing()){
                    var target=button(dialog,action);
                    if(target!=null){clicked[0]=true;target.doClick(0);}
                    else dialog.dispose();
                }
            }
        });
        button(app,"Design Space").doClick(0);
        assertTrue(clicked[0],action);
    }

    @Test void sharedDesignSearchPreservesStoreAndRevision() throws Exception {
        var first=new SharedPublicationLibrary.Job("a",1,"East","Certificates","abc",100);
        var second=new SharedPublicationLibrary.Job("b",2,"West","Certificates","def",100);
        SwingUtilities.invokeAndWait(()->{
            var picker=new BadgeTemplatePicker(DesignSpacePicker.choices(List.of(first,second)),
                    new javax.swing.JPanel(),choice->{});
            picker.search("west cert");
            assertSame(second,picker.selection().job());
            picker.search("missing");
            assertNull(picker.selection());
        });
    }

    private static javax.swing.JButton button(java.awt.Container root,String label) {
        for(var child:root.getComponents()){
            if(child instanceof javax.swing.JButton found && label.equals(found.getText()))return found;
            if(child instanceof java.awt.Container group){
                var found=button(group,label);
                if(found!=null)return found;
            }
        }
        return null;
    }

    private static Publication job(String mode,double width,double height) {
        var job=new Publication();
        job.template=true;job.designSpaceOutput=mode;job.width=width;job.height=height;
        job.mergeColumns.add("name");
        var text=new Publication.Element();
        text.text="{{name}}";text.width=48;text.height=12;
        job.pages.get(0).objects.add(text);
        return job;
    }

    private static void assertPixels(BufferedImage expected,BufferedImage actual) {
        assertEquals(expected.getWidth(),actual.getWidth());
        assertEquals(expected.getHeight(),actual.getHeight());
        int width=expected.getWidth(),height=expected.getHeight();
        assertArrayEquals(expected.getRGB(0,0,width,height,null,0,width),
                actual.getRGB(0,0,width,height,null,0,width));
    }

    private static int ink(BufferedImage image) {
        int count=0;
        for(int y=0;y<image.getHeight();y++)
            for(int x=0;x<image.getWidth();x++)
                if((image.getRGB(x,y)&0xffffff)<0xdddddd)count++;
        return count;
    }
}

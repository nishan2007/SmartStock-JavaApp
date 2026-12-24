package gy.deckers.studio;

import org.junit.jupiter.api.Test;
import publishing.Publication;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.awt.print.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class LetterTransferTest {
    private static Publication job(double width, double height) {
        var p = new Publication();
        p.width = width * 25.4 + 6;
        p.height = height * 25.4 + 6;
        p.sublimationBleed = 3.;
        p.print.width = 215.9;
        p.print.height = 279.4;
        p.mirrorTransfer = true;
        for (int i=0; i<2; i++) {
            var e = new Publication.Element();
            e.type = "RECT";
            e.width = p.width - 6;
            e.height = 2;
            e.x = 3;
            e.y = i == 0 ? 3 : p.height - 5;
            e.stroke = "none";
            e.fill = i == 0 ? "#ff0000" : "#0000ff";
            p.pages.get(0).objects.add(e);
        }
        return PublicationPrintOptions.select(p, List.of(0), false, false);
    }

    private static PageFormat letter(double margin) {
        var paper = new Paper();
        paper.setSize(612,792);
        paper.setImageableArea(margin,12,612 - 2 * margin,768);
        var page = new PageFormat();
        page.setPaper(paper);
        return page;
    }

    private static BufferedImage render(Printable art, PageFormat page) throws Exception {
        var image = new BufferedImage(612,792,BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
            assertEquals(Printable.PAGE_EXISTS,art.print(g,page,0));
            assertEquals(Printable.NO_SUCH_PAGE,art.print(g,page,1));
        } finally { g.dispose(); }
        return image;
    }

    @Test void nineByEightAndAQuarterFitsOrCropsOnlyAfterExplicitChoice() throws Exception {
        var p = job(9,8.25);
        var page = letter(18);
        assertTrue(PublicationPrinting.needsBleedTrim(p,page));
        var plan = LetterTransfer.plan(p,page);
        assertTrue(plan.rotated());
        assertFalse(plan.actualFits());
        assertEquals(201.2/215.55,plan.fit(),.00001);
        assertEquals(6.175,plan.lostX(),.00001);
        assertEquals(0,plan.lostY());
        assertThrows(PrinterException.class, () -> plan.printable(p,LetterTransfer.Mode.ACTUAL));
        var fit = plan.printable(p,LetterTransfer.Mode.FIT);
        var whole = render(fit,page);
        assertEquals(Color.BLUE.getRGB(),whole.getRGB(31,396));
        assertEquals(Color.RED.getRGB(),whole.getRGB(580,396));
        assertEquals(Color.BLACK.getRGB(),whole.getRGB(17,396));
        var crop = render(plan.printable(p,LetterTransfer.Mode.CROP),page);
        assertEquals(Color.WHITE.getRGB(),crop.getRGB(20,396));
        assertEquals(Color.WHITE.getRGB(),crop.getRGB(591,396));
        assertThrows(PrinterException.class, () -> render(fit,letter(25)));
        var borderless = letter(0);
        var exact = LetterTransfer.plan(p,borderless);
        assertTrue(exact.actualFits());
        var full = render(exact.printable(p,LetterTransfer.Mode.ACTUAL),borderless);
        assertEquals(Color.BLUE.getRGB(),full.getRGB(11,396));
        assertEquals(Color.RED.getRGB(),full.getRGB(600,396));
        assertEquals(234.6,p.width,.001);
        assertEquals(215.55,p.height,.001);
    }

    @Test void oversizedSquareBypassesPackingForOneSheetOnly() throws Exception {
        var p = job(9.75,9.8);
        assertTrue(PublicationPrinting.needsLargerSheet(p));
        var page = letter(18);
        var plan = LetterTransfer.plan(p,page);
        assertEquals(201.2/253.65,plan.fit(),.00001);
        render(plan.printable(p,LetterTransfer.Mode.FIT),page);
        p.print.quantity = 2;
        assertFalse(LetterTransfer.eligible(p));
    }

    @Test void entireBleedSurvivesEvenWhenOnlyTheBleedWouldClip() throws Exception {
        var p = job(9,8.25);
        p.pages.get(0).objects.clear();
        for (double x : new double[]{0,p.width-2}) for (double y : new double[]{0,p.height-2}) {
            var mark = new Publication.Element();
            mark.type="RECT";
            mark.x=x; mark.y=y;
            mark.width=mark.height=2;
            mark.stroke="none";
            mark.fill="#ff0000";
            p.pages.get(0).objects.add(mark);
        }
        for (double margin : new double[]{6,18,72}) {
            var page = letter(margin);
            var plan = LetterTransfer.plan(p,page);
            assertFalse(plan.actualFits());
            var image = render(plan.printable(p,LetterTransfer.Mode.FIT),page);
            double scale = plan.fit()*PublicationPrinting.POINTS_PER_MM;
            for (int dx : new int[]{-1,1}) for (int dy : new int[]{-1,1}) {
                int x = (int)(306+dx*(p.height/2-1)*scale);
                int y = (int)(396+dy*(p.width/2-1)*scale);
                assertEquals(Color.RED.getRGB(),image.getRGB(x,y));
                assertEquals(Color.BLACK.getRGB(),image.getRGB((int)margin+1,y));
            }
        }
    }

    @Test void reportedMarginsReplaceOneInchDefaultsAndSurvivePermissiveDriver() {
        var p=job(9,8.25);
        var settings=PublicationPrinting.settings(p,"Letter");
        var area=javax.print.attribute.standard.MediaPrintableArea.class;
        settings.add(new javax.print.attribute.standard.MediaPrintableArea(1,1,6.5f,9,25400));
        var hardware=new javax.print.attribute.standard.MediaPrintableArea(.25f,.25f,8,10.5f,25400);
        var service=(javax.print.PrintService)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class[]{javax.print.PrintService.class},(proxy,method,args)->{
                    if(method.getName().equals("isAttributeValueSupported"))return true;
                    assertNull(((javax.print.attribute.AttributeSet)args[2]).get(area));
                    return new javax.print.attribute.standard.MediaPrintableArea[]{hardware};
                });
        PublicationPrinting.selectedPrinterArea(p,service,settings);
        assertSame(hardware,settings.get(area));
    }
}

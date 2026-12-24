package gy.deckers.studio;

import org.junit.jupiter.api.Test;
import publishing.Publication;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class RisoPreviewNavigationTest {
    private static <T> T edt(Callable<T> action)throws Exception{
        var task=new FutureTask<>(action);
        SwingUtilities.invokeAndWait(task);
        return task.get();
    }
    private static Object field(Object owner,String name)throws Exception{
        var f=owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }
    private static void await(Callable<Boolean> ready)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while(!edt(ready)){
            if(System.nanoTime()>deadline)fail("The selected preview did not finish");
            Thread.sleep(25);
        }
    }
    @Test void scrollingDuringThumbnailRenderingLoadsTheLastVisiblePage()throws Exception{
        assumeFalse(GraphicsEnvironment.isHeadless());
        var p=new LinkedRisoTest().document();
        for(int i=1;i<120;i++)p.pages.add(new LinkedRisoTest().document().pages.get(0));
        var strip=edt(()->{
            var navigation=new PublicationPages(page->{});
            navigation.update(p,0);
            navigation.setSize(250,500);
            navigation.addNotify();
            navigation.validate();
            return navigation;
        });
        try{
            edt(()->{
                var render=PublicationPages.class.getDeclaredMethod("renderVisible");
                render.setAccessible(true);
                render.invoke(strip);
                strip.select(119);
                assertEquals(119,strip.list.getLastVisibleIndex());
                ((Timer)field(strip,"refresh")).stop();
                render.invoke(strip);
                return null;
            });
            await(()->((java.util.Map<?,?>)field(strip,"images")).get(119)!=null);
        }finally{edt(()->{strip.removeNotify();return null;});}
    }
    @Test void printPreviewKeepsLastSelectionAfterRapidChanges()throws Exception{
        assumeFalse(GraphicsEnvironment.isHeadless());
        var p=new LinkedRisoTest().document();
        var left=LinkedRiso.add(p,0);
        var right=LinkedRiso.add(p,0);
        LinkedRiso.assign(p,0,List.of(p.pages.get(0).objects.get(0).id),left.id);
        LinkedRiso.assign(p,0,List.of(p.pages.get(0).objects.get(1).id),right.id);
        var job=LinkedRisoOutput.job(p,0,List.of(left.id,right.id));
        var dialog=edt(()->{
            var constructor=RisoPrintPreview.class.getDeclaredConstructor(Component.class,LinkedRisoOutput.Job.class);
            constructor.setAccessible(true);
            var d=constructor.newInstance(new JPanel(),job);
            var render=RisoPrintPreview.class.getDeclaredMethod("render",int.class);
            render.setAccessible(true);
            for(int i=0;i<8;i++)render.invoke(d,i%2);
            return d;
        });
        try{
            await(()->((JButton)field(dialog,"print")).isEnabled());
            var image=edt(()->(BufferedImage)field(field(dialog,"sheet"),"image"));
            assertEquals(Color.WHITE.getRGB(),image.getRGB(76,76));
            assertEquals(Color.BLACK.getRGB(),image.getRGB(170,76));
        }finally{edt(()->{dialog.dispose();return null;});}
    }
    @Test void changingSheetsDuringSeparationRendersLatestSheet()throws Exception{
        assumeFalse(GraphicsEnvironment.isHeadless());
        var p=new LinkedRisoTest().document();
        p.pages.get(0).objects.remove(1);
        var second=new LinkedRisoTest().document().pages.get(0);
        second.objects.remove(0);
        p.pages.add(second);
        var dialog=edt(()->{
            var constructor=RisoSeparationDialog.class.getDeclaredConstructor(Component.class,Publication.class);
            constructor.setAccessible(true);
            var d=constructor.newInstance(new JPanel(),p);
            d.addNotify();
            return d;
        });
        try{
            Callable<Boolean> ready=()->!((boolean)field(dialog,"busy"))&&((JLabel)field(dialog,"image")).getIcon()!=null;
            await(ready);
            edt(()->{
                var sheet=(JSpinner)field(dialog,"sheet");
                sheet.setValue(2);sheet.setValue(1);sheet.setValue(2);sheet.setValue(1);
                return null;
            });
            await(ready);
            var image=edt(()->(BufferedImage)((ImageIcon)((JLabel)field(dialog,"image")).getIcon()).getImage());
            assertNotEquals(Color.WHITE.getRGB(),image.getRGB(51,51));
            assertEquals(Color.WHITE.getRGB(),image.getRGB(115,51));
        }finally{edt(()->{dialog.dispose();return null;});}
    }
}

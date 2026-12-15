package ui.screens;

import com.google.gson.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import javax.swing.*;
import java.awt.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="java.awt.headless",matches="false")
class WebStatusDialogTest {
    @Test void groupedScreenKeepsThePicsErrorSeparateFromTheStorefront()throws Exception{
        var data=snapshot();
        var rows=data.getAsJsonArray("services");
        for(String id:java.util.List.of("website","employee","pics","picsUploads")){
            var row=rows.get(0).getAsJsonObject().deepCopy();
            row.addProperty("id",id);row.addProperty("name",id);
            if(id.equals("pics"))row.addProperty("error","PICS page unreachable");
            rows.add(row);
        }
        SwingUtilities.invokeAndWait(()->{
            var dialog=new WebStatusDialog(null,data);
            try{
                for(String label:java.util.List.of("Deckers Web App","Customer Website","PICS Web App","Store Infrastructure","PICS page unreachable"))
                    assertTrue(contains(dialog,label),label);
                assertTrue(findButton(dialog,"Errors (1)").isVisible());
            }finally{dialog.dispose();}
        });
    }
    @Test void fastFirstResponseRendersWithoutWaitingForWindowOpened() throws Exception {
        AtomicReference<WebStatusDialog> window=new AtomicReference<>();
        AtomicInteger calls=new AtomicInteger();
        try {
            SwingUtilities.invokeAndWait(()->{
                var dialog=new WebStatusDialog(null,null,()->{calls.incrementAndGet();return snapshot();});
                // Explicit showing must load even when window listeners have been removed.
                for(var listener:dialog.getWindowListeners())dialog.removeWindowListener(listener);
                dialog.setLocation(-2000,-2000);window.set(dialog);dialog.setVisible(true);
            });
            awaitText(window.get(),"Server uptime");
            assertEquals(1,calls.get());
            SwingUtilities.invokeAndWait(()->{
                window.get().setVisible(true);
                assertEquals(1,calls.get());
                var image=new java.awt.image.BufferedImage(1080,790,java.awt.image.BufferedImage.TYPE_INT_RGB);
                var graphics=image.createGraphics();window.get().paint(graphics);graphics.dispose();
                try {javax.imageio.ImageIO.write(image,"png",new java.io.File("target/web-status-loaded.png"));}catch(Exception e){throw new RuntimeException(e);}
            });
        } finally {if(window.get()!=null)SwingUtilities.invokeAndWait(()->window.get().dispose());}
    }
    @Test void failedFirstResponseShowsErrorAndRefreshRecovers() throws Exception {
        AtomicReference<WebStatusDialog> window=new AtomicReference<>();AtomicInteger calls=new AtomicInteger();
        try {
            SwingUtilities.invokeAndWait(()->{
                var dialog=new WebStatusDialog(null,null,()->{if(calls.getAndIncrement()==0)throw new java.io.IOException("Server unreachable");return snapshot();});
                dialog.setLocation(-2000,-2000);window.set(dialog);dialog.setVisible(true);
            });
            awaitText(window.get(),"Could not load store status");
            SwingUtilities.invokeAndWait(()->findRefresh(window.get()).doClick());
            awaitText(window.get(),"Server uptime");
            assertEquals(2,calls.get());
        } finally {if(window.get()!=null)SwingUtilities.invokeAndWait(()->window.get().dispose());}
    }
    @Test void failedStartRefreshesStatusAndKeepsCommandError()throws Exception{
        var data=snapshot();data.addProperty("canControl",true);
        var row=data.getAsJsonArray("services").get(0).getAsJsonObject();
        row.addProperty("id","managedNetworkTunnel");row.addProperty("running",false);
        row.addProperty("canStop",false);row.addProperty("controllable",true);
        AtomicReference<WebStatusDialog> window=new AtomicReference<>();
        AtomicReference<String> command=new AtomicReference<>();
        AtomicInteger loads=new AtomicInteger();
        try{
            SwingUtilities.invokeAndWait(()->{
                var dialog=new WebStatusDialog(null,null,()->{loads.incrementAndGet();return data;},(id,action,key)->{
                    command.set(id+" "+action+" "+java.util.UUID.fromString(key));
                    throw new java.io.IOException("Connector task missing");
                });
                window.set(dialog);dialog.setLocation(-2000,-2000);dialog.setVisible(true);
            });
            awaitText(window.get(),"Server uptime");
            SwingUtilities.invokeAndWait(()->{
                assertNull(findButton(window.get(),"Stop"));
                findButton(window.get(),"Start").doClick();
            });
            awaitText(window.get(),"Updated ");
            assertEquals(2,loads.get());
            assertTrue(command.get().startsWith("managedNetworkTunnel START "));
            SwingUtilities.invokeAndWait(()->{
                assertTrue(findButton(window.get(),"Errors (1)").isVisible());
                assertTrue(findButton(window.get(),"Start").isEnabled());
            });
        }finally{if(window.get()!=null)SwingUtilities.invokeAndWait(()->window.get().dispose());}
    }
    @Test void enabledGatewayWithoutHeartbeatShowsErrorsAndStop()throws Exception{
        var data=snapshot();data.addProperty("canControl",true);
        var row=data.getAsJsonArray("services").get(0).getAsJsonObject();
        row.addProperty("id","employee");row.addProperty("name","Employee workspace");
        row.addProperty("enabled",true);row.addProperty("running",false);row.addProperty("controllable",true);
        row.addProperty("error","No heartbeat");row.getAsJsonObject("metrics").addProperty("lastErrorCode",503);
        row.getAsJsonObject("metrics").addProperty("lastErrorAt",1791320000000L);
        AtomicReference<WebStatusDialog> window=new AtomicReference<>();
        try{
            SwingUtilities.invokeAndWait(()->{
                var dialog=new WebStatusDialog(null,null,()->data);window.set(dialog);
                dialog.setSize(680,520);dialog.setLocation(-2000,-2000);dialog.setVisible(true);
            });
            awaitText(window.get(),"No heartbeat");
            SwingUtilities.invokeAndWait(()->{
                var dialog=window.get();
                assertTrue(contains(dialog,"HTTP 503"));
                assertTrue(findButton(dialog,"Errors (2)").isVisible());
                assertTrue(findButton(dialog,"Stop").isEnabled());
                assertTrue(findButton(dialog,"Restart").isEnabled());
                assertFalse(findButton(dialog,"Start").isEnabled());
                data.addProperty("canControl",false);findRefresh(dialog).doClick();
            });
            awaitText(window.get(),"Viewing status");
            SwingUtilities.invokeAndWait(()->assertNull(findButton(window.get(),"Stop")));
        }finally{if(window.get()!=null)SwingUtilities.invokeAndWait(()->window.get().dispose());}
    }
    static JButton findRefresh(Container c){return findButton(c,"Refresh");}
    static JButton findButton(Container c,String name){for(Component child:c.getComponents()){if(child instanceof JButton b && name.equals(b.getText()))return b;if(child instanceof Container nested){JButton found=findButton(nested,name);if(found!=null)return found;}}return null;}
    static boolean contains(Container c,String text){for(Component child:c.getComponents()){if(child instanceof JLabel label&&label.getText().contains(text))return true;if(child instanceof Container nested&&contains(nested,text))return true;}return false;}
    static void awaitText(Container c,String text)throws Exception {long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);AtomicBoolean found=new AtomicBoolean();while(System.nanoTime()<deadline){SwingUtilities.invokeAndWait(()->found.set(contains(c,text)));if(found.get())return;Thread.sleep(25);}fail("Missing visible status: "+text);}
    static JsonObject snapshot(){return JsonParser.parseString("""
        {"usage":{"uptimeMs":123000,"heapUsed":1048576,"heapMax":2097152,"cpuPercent":2.5,"threads":20},
        "canControl":false,"checkedAt":1791320000000,"role":"PRIMARY","services":[
        {"id":"lan","name":"Register & SmartStudio API","description":"Authenticated HTTPS store API","running":true,"healthy":true,"url":"HTTPS 8443","controllable":false,"note":"Monitoring only","metrics":{"available":false}}]}
        """).getAsJsonObject();}
}

package gy.deckers.studio;

import java.awt.*;
import java.awt.event.*;
import java.awt.image.*;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;

class DocumentsPanelTest {
    private static <T extends Component> T find(Container root,Class<T> type,String text){
        for(Component child:root.getComponents()){
            if(type.isInstance(child)&&(text==null||text.equals(((JButton)child).getText())))return type.cast(child);
            if(child instanceof Container nested){
                T result=find(nested,type,text);
                if(result!=null)return result;
            }
        }
        return null;
    }
    @Test void blankPageRendersAndAcceptsTypingInWorkspace()throws Exception{
        assumeFalse(GraphicsEnvironment.isHeadless());
        assumeTrue(Files.exists(WordEngine.runtime().resolve("python.exe")));
        AtomicReference<JFrame> frame=new AtomicReference<>();
        AtomicReference<DocumentsPanel> panel=new AtomicReference<>();
        try{
            SwingUtilities.invokeAndWait(()->{
                var window=new JFrame("Documents test");frame.set(window);
                var editor=new DocumentsPanel();panel.set(editor);
                window.setContentPane(editor);window.setSize(1200,760);
                window.setLocation(-4000,-4000);window.setVisible(true);
                find(editor,JButton.class,"Blank document").doClick();
            });
            var engine=DocumentsPanel.class.getDeclaredField("engine");engine.setAccessible(true);
            var tile=WordCanvas.class.getDeclaredField("tile");tile.setAccessible(true);
            var canvas=find(panel.get(),WordCanvas.class,null);
            var state=new AtomicReference<BufferedImage>();
            for(int i=0;i<300&&state.get()==null;i++){
                Thread.sleep(100);
                SwingUtilities.invokeAndWait(()->{
                    try{state.set((BufferedImage)tile.get(canvas));}catch(Exception ex){throw new RuntimeException(ex);}
                });
            }
            assertNotNull(state.get(),"No page shown");
            SwingUtilities.invokeAndWait(()->{
                assertTrue(canvas.getHeight()>400);
                panel.get().shortcut(KeyEvent.VK_B,false);
                for(char ch:"A shared letter".toCharArray()){
                    var event=new KeyEvent(canvas,KeyEvent.KEY_TYPED,System.currentTimeMillis(),0,KeyEvent.VK_UNDEFINED,ch);
                    for(var listener:canvas.getKeyListeners())listener.keyTyped(event);
                }
            });
            Thread.sleep(1400);
            SwingUtilities.invokeAndWait(()->{
                var editor=panel.get();
                BufferedImage image=new BufferedImage(editor.getWidth(),editor.getHeight(),BufferedImage.TYPE_INT_RGB);
                var g=image.createGraphics();editor.printAll(g);g.dispose();
                try{
                    ImageIO.write(image,"png",Path.of("target/documents-workspace.png").toFile());
                    assertNotSame(state.get(),tile.get(canvas));
                    assertNotNull(engine.get(editor));
                }catch(Exception ex){throw new RuntimeException(ex);}
            });
        }finally{
            SwingUtilities.invokeAndWait(()->{
                if(panel.get()!=null)panel.get().shutdown();
                if(frame.get()!=null)frame.get().dispose();
            });
        }
    }
}

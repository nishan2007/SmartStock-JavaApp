package gy.deckers.studio;
import org.junit.jupiter.api.Test;
import javax.swing.*;
import java.awt.*;
import publishing.*;
import static org.junit.jupiter.api.Assertions.*;

class RisoSubPagesDialogTest {
    @Test void lastPageStillShowsAssignedInkWhenAnotherThumbnailFails()throws Exception{
        org.junit.jupiter.api.Assumptions.assumeFalse(GraphicsEnvironment.isHeadless());
        Publication source=new LinkedRisoTest().document();
        for(int i=0;i<119;i++)source.pages.add(new LinkedRisoTest().document().pages.get(0));
        int last=source.pages.size()-1;
        var selected=LinkedRiso.add(source,last);
        LinkedRiso.assign(source,last,java.util.List.of(source.pages.get(last).objects.get(0).id),selected.id);
        LinkedRiso.add(source,last).color="invalid";
        var constructor=RisoSubPagesDialog.class.getDeclaredConstructor(Component.class,Publication.class,int.class,String.class);
        constructor.setAccessible(true);
        var dialog=new java.util.concurrent.atomic.AtomicReference<RisoSubPagesDialog>();
        var finished=new java.util.concurrent.CountDownLatch(1);
        try{
            SwingUtilities.invokeAndWait(()->{
                try{
                    var editor=constructor.newInstance(new JPanel(),source,0,LinkedRiso.MAIN);
                    dialog.set(editor);
                    editor.addNotify();
                    var render=RisoSubPagesDialog.class.getDeclaredMethod("renderPreviews");
                    render.setAccessible(true);
                    render.invoke(editor);
                    var pages=(JComboBox<?>)field(editor,"mainPages");
                    pages.setSelectedIndex(last);
                    pages.setSelectedIndex(1);
                    pages.setSelectedIndex(last);
                    ((JList<?>)field(editor,"list")).setSelectedIndex(2);
                    ((Timer)field(editor,"refresh")).stop();
                    render.invoke(editor);
                    ((SwingWorker<?,?>)field(editor,"previewWorker")).addPropertyChangeListener(event->{
                        if(event.getNewValue()==SwingWorker.StateValue.DONE)finished.countDown();
                    });
                }catch(Exception ex){throw new RuntimeException(ex);}
            });
            assertTrue(finished.await(10,java.util.concurrent.TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(()->{
                try{
                    var image=(java.awt.image.BufferedImage)field(dialog.get(),"canvasImage");
                    assertNotNull(image);
                    assertNotEquals(Color.WHITE.getRGB(),image.getRGB(150,150));
                    assertEquals(Color.WHITE.getRGB(),image.getRGB(525,150));
                    assertEquals(2,((Publication)field(dialog.get(),"document")).pages.get(0).objects.size());
                }catch(Exception ex){throw new RuntimeException(ex);}
            });
        }finally{SwingUtilities.invokeAndWait(()->{if(dialog.get()!=null)dialog.get().dispose();});}
    }
    Object field(Object object,String name)throws Exception{var f=object.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(object);}
    JButton button(Container root,String name){for(var child:root.getComponents()){if(child instanceof JButton b&&b.getText().equals(name))return b;if(child instanceof Container c){var found=button(c,name);if(found!=null)return found;}}return null;}
    @Test void selectedObjectsCreateLinkedPageAndMovementUndoAndRemovalPreserveSource()throws Exception{
        org.junit.jupiter.api.Assumptions.assumeFalse(GraphicsEnvironment.isHeadless());
        SwingUtilities.invokeAndWait(()->{RisoSubPagesDialog dialog=null;try{
            Publication original=new LinkedRisoTest().document();var constructor=RisoSubPagesDialog.class.getDeclaredConstructor(Component.class,Publication.class,int.class,String.class);constructor.setAccessible(true);dialog=constructor.newInstance(new JPanel(),original,0,LinkedRiso.MAIN);
            JTable table=(JTable)field(dialog,"objects");table.setRowSelectionInterval(0,0);button(dialog,"Add sub-page").doClick();var p=(Publication)field(dialog,"document");String id=p.pages.get(0).risoPages.get(0).id;assertEquals(1,LinkedRiso.visible(p,0,id).size());assertTrue(original.pages.get(0).risoPages.isEmpty());
            table.setRowSelectionInterval(0,0);var canvas=(TemplateWorkspace)field(dialog,"canvas");canvas.getActionMap().get("shift RIGHT").actionPerformed(null);assertEquals(6,LinkedRiso.visible(p,0,id).get(0).x);assertEquals(1,canvas.selectedIndices().length);assertEquals(1,table.getSelectedRowCount());button(dialog,"Undo").doClick();p=(Publication)field(dialog,"document");assertEquals(5,LinkedRiso.visible(p,0,id).get(0).x);
            button(dialog,"Remove sub-page").doClick();p=(Publication)field(dialog,"document");assertEquals(2,p.pages.get(0).objects.size());assertTrue(p.pages.get(0).risoPages.isEmpty());assertEquals(2,LinkedRiso.visible(p,0,LinkedRiso.UNASSIGNED).size());
        }catch(Exception ex){throw new RuntimeException(ex);}finally{if(dialog!=null)dialog.dispose();}});
    }
}

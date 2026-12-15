package gy.deckers.studio;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import javax.swing.*;
import java.awt.*;
import static org.junit.jupiter.api.Assertions.*;

class StudioPhotoPickerTest {
    @Test void templatePickerOffersPreviewAndSelectionWithoutQueueAdministration()throws Exception {
        SwingUtilities.invokeAndWait(()->{
            var picker=StudioPhotoQueuePanel.picker(photos->fail("No photo was selected"),false);
            assertNotNull(button(picker,"Insert selected photo"));
            assertNotNull(button(picker,"Use original photo"));
            assertNotNull(button(picker,"Refresh"));
            assertNull(button(picker,"Delete selected…"));
            assertNull(button(picker,"Pair staff phone / QR…"));
            assertNotNull(component(picker,SheetPreview.class));
            assertEquals(ListSelectionModel.SINGLE_SELECTION,component(picker,JTable.class).getSelectionModel().getSelectionMode());
            button(picker,"Insert selected photo").doClick();
            picker.reset();
        });
    }
    @Test void insertionPickerKeepsNonAdjacentPhotosSelectedAsTheQueueRefreshes()throws Exception {
        SwingUtilities.invokeAndWait(()->{
            var picker=StudioPhotoQueuePanel.picker(photos->fail("No insertion was requested"),true);
            var table=component(picker,JTable.class);
            assertEquals(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION,table.getSelectionModel().getSelectionMode());
            assertNotNull(button(picker,"Insert selected photos"));
            assertNotNull(button(picker,"Insert originals"));

            picker.updateListing(listing("A","B","C"));
            table.addRowSelectionInterval(0,0);
            table.addRowSelectionInterval(2,2);
            picker.updateListing(listing("D","A","B","C"));
            assertArrayEquals(new int[]{1,3},table.getSelectedRows());
            picker.updateListing(listing("D","B","C"));
            assertArrayEquals(new int[]{2},table.getSelectedRows());
            assertEquals("C",table.getValueAt(2,0));
            picker.reset();
        });
    }
    @Test void standaloneQueueKeepsPassportAndAdministrationActions()throws Exception {
        SwingUtilities.invokeAndWait(()->{
            var queue=new StudioPhotoQueuePanel(photo->{});
            assertNotNull(button(queue,"Use in Passport Pictures"));
            assertNotNull(button(queue,"Delete selected…"));
            assertEquals(ListSelectionModel.SINGLE_SELECTION,component(queue,JTable.class).getSelectionModel().getSelectionMode());
            queue.reset();
        });
    }
    private static JButton button(Component c,String text){
        if(c instanceof JButton b&&text.equals(b.getText()))return b;
        if(c instanceof Container n)for(Component child:n.getComponents()){var found=button(child,text);if(found!=null)return found;}
        return null;
    }
    private static <T extends Component> T component(Component c,Class<T> type){
        if(type.isInstance(c))return type.cast(c);
        if(c instanceof Container n)for(Component child:n.getComponents()){
            T found=component(child,type);
            if(found!=null)return found;
        }
        return null;
    }
    private static JsonArray listing(String... names){
        var data=new JsonArray();
        for(String name:names){
            var row=new JsonObject();
            row.addProperty("id",name);
            row.addProperty("name",name);
            row.addProperty("createdAt",0);
            row.addProperty("printedAt",0);
            data.add(row);
        }
        return data;
    }
}

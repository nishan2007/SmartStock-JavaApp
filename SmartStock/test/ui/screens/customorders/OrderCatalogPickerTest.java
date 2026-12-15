package ui.screens.customorders;

import org.junit.jupiter.api.Test;
import services.CustomOrderDataService.CustomItemOption;
import services.CustomOrderDataService.VariantOption;
import ui.screens.customorders.OrderItemPicker.Choice;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;

class OrderCatalogPickerTest {
    private final CustomItemOption books=new CustomItemOption(8L,"BILLBOOK",null,null,null,"SERVICE","FIXED",
            null,true,null,null,null,null,null,"parent.png");

    private VariantOption book(long id,String size,String image){
        return new VariantOption(id,"Carbonless billbook",size,null,size,null,null,BigDecimal.valueOf(1000),image);
    }
    private static Stream<Component> children(Container parent){
        return java.util.Arrays.stream(parent.getComponents()).flatMap(c->c instanceof Container child
                ?Stream.concat(Stream.of(c),children(child)):Stream.of(c));
    }
    private static JButton action(Container parent,String name){
        return children(parent).filter(c->c instanceof JButton b&&name.equals(b.getText()))
                .map(JButton.class::cast).findFirst().orElseThrow();
    }

    @Test void photosPreferActualVariantAndMatchAllBillbookLayouts()throws Exception{
        var variant=book(201,"5.5X8.5","variant.png");
        assertEquals("variant.png",OrderCatalogPicker.photoReference(new Choice(books,variant,1,null)));
        assertEquals("parent.png",OrderCatalogPicker.photoReference(new Choice(books,null,1,null)));
        var sizes=List.of("","5.5X8.5","8.5X11 (4 PER SHEET)","8.5X11 (6 PER SHEET)","8.5X11 (3PER SHEET)");
        var icons=List.of("billbook","half-letter","4-per-sheet","6-per-sheet","3-per-sheet");
        for(int i=0;i<sizes.size();i++){
            var choice=new Choice(books,book(i,sizes.get(i),null),1,null);
            assertEquals(icons.get(i),OrderCatalogPicker.billbookArt(choice));
            var image=javax.imageio.ImageIO.read(getClass().getResource("/Images/billbooks/"+icons.get(i)+".png"));
            assertEquals(512,image.getWidth());
        }
    }

    @Test void editingCardsSurvivesVariantChangesAndPreservesMultilineNotes()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            var choices=new ArrayList<Choice>();
            var model=new DefaultTableModel(0,6);
            OrderItemPicker.addProduct(choices,model,books,List.of(book(201,"5.5X8.5",null),
                    book(203,"8.5X11 (4 PER SHEET)",null)),201L,false);
            var picker=new OrderCatalogPicker(choices,model,false);
            picker.select(0);
            children(picker).filter(JTextField.class::isInstance).map(JTextField.class::cast).findFirst().orElseThrow().setText("6");
            children(picker).filter(JTextArea.class::isInstance).map(JTextArea.class::cast).findFirst().orElseThrow().setText("Invoices\n001–300");
            action(picker,"Add another set").doClick();
            var notes=children(picker).filter(JTextArea.class::isInstance).map(JTextArea.class::cast).toList();
            assertEquals(2,notes.size());assertEquals("",notes.get(1).getText());
            notes.get(1).setText("Receipts 301–600");
            picker.select(2);picker.select(0);
            assertTrue(children(picker).anyMatch(c->c instanceof JLabel l&&"12 pieces    |    G$12,000".equals(l.getText())));
            var result=OrderItemPicker.read(model,choices,false,false);
            assertEquals(2,result.size());
            assertEquals("Invoices\n001–300",result.get(0).notes());
            assertEquals("Receipts 301–600",result.get(1).notes());
            assertTrue(result.stream().allMatch(c->c.quantity()==6&&c.variant().variantId()==201));
            model.setValueAt(0,1,4);
            assertThrows(IllegalArgumentException.class,()->OrderItemPicker.read(model,choices,false,false));
        });
    }
}

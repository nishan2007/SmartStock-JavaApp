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

    @Test void reopeningManualSetsRestoresNotesAndAllowsQuantityAndCardChanges() throws Exception {
        SwingUtilities.invokeAndWait(()->{
            var item=new CustomItemOption(null,"Manual mug","11 oz","Red",null,"SERVICE","FIXED",
                    null,false,null,null,null,null,null);
            var cart=new ArrayList<CustomOrders.CartLine>();
            new Choice(item,null,2,BigDecimal.TEN,"Red logo").append(cart);
            var edit=new OrderSetEdit(cart,List.of());
            var picker=new OrderCatalogPicker(edit,false);
            assertTrue(action(picker,"Save changes").isEnabled());
            var notes=children(picker).filter(JTextArea.class::isInstance).map(JTextArea.class::cast).findFirst().orElseThrow();
            assertEquals("Red logo",notes.getText());
            notes.setText("Blue logo");
            action(picker,"−").doClick();
            action(picker,"Add another set").doClick();
            assertEquals(2,edit.getRowCount());
            assertEquals(2,edit.apply(cart,false).size());
            assertEquals("Blue logo",edit.apply(cart,false).get(0).request().orderInstructions());
            assertEquals("Red logo",cart.get(0).request().orderInstructions());
            children(picker).filter(c->c instanceof JButton b&&"Remove".equals(b.getText()))
                    .map(JButton.class::cast).skip(1).findFirst().orElseThrow().doClick();
            assertEquals(1,edit.apply(cart,false).size());
        });
    }

    @Test void bannerSetsRequireDimensionsAndBillByRollWidth()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            var banner=new CustomItemOption(9L,"Banner",null,null,"B","SERVICE","AREA",
                    null,false,BigDecimal.valueOf(100),"SQ_FT","IN",BigDecimal.valueOf(48),null);
            var choices=new ArrayList<Choice>();
            var model=new DefaultTableModel(0,6);
            OrderItemPicker.addProduct(choices,model,banner,java.util.Collections.singletonList(null),null,false);
            assertEquals(choices.get(0).price(),new OrderCartScan.Match(banner,null,null).choice().price());
            var picker=new OrderCatalogPicker(choices,model,false);
            picker.select(0);
            var confirm=action(picker,"Add to order");
            assertFalse(confirm.isEnabled());
            var fields=children(picker).filter(JLabel.class::isInstance).map(JLabel.class::cast)
                    .filter(l->l.getLabelFor() instanceof JTextField && l.getText().endsWith("(IN)"))
                    .map(l->(JTextField)l.getLabelFor()).toList();
            fields.get(0).setText("36");
            fields.get(1).setText("24");
            assertFalse(confirm.isEnabled());
            children(picker).filter(JComboBox.class::isInstance).map(JComboBox.class::cast)
                    .filter(c->"Select orientation".equals(c.getSelectedItem())).findFirst().orElseThrow().setSelectedItem("Landscape");
            assertTrue(confirm.isEnabled());
            fields.get(0).setText("0");
            assertFalse(confirm.isEnabled());
            fields.get(0).setText("36");
            action(picker,"Add another set").doClick();
            model.setValueAt("12",1,7);
            model.setValueAt("Portrait",1,8);
            picker.select(0);
            assertTrue(children(picker).anyMatch(c->c instanceof JLabel l&&"2 pieces    |    G$1,200".equals(l.getText())));
            var result=OrderItemPicker.read(model,choices,false,false);
            var lines=new ArrayList<CustomOrders.CartLine>();
            result.forEach(c->c.append(lines));
            var first=lines.get(0);
            assertEquals(36,first.request().widthValue().intValueExact());
            assertEquals(8,first.request().areaValue().intValueExact());
            assertEquals(800,first.request().unitPrice().intValueExact());
            assertTrue(OrderPieces.variation(first).label().contains("Landscape"));
            var edited=OrderPieces.resizeDesign(first,result.get(1));
            assertEquals(first.identity(),edited.identity());
            assertEquals(400,edited.request().unitPrice().intValueExact());
            assertEquals("Portrait",CustomOrders.designOrientation(edited.request().customizationDetails()));
        });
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

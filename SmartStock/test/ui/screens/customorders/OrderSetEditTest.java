package ui.screens.customorders;

import org.junit.jupiter.api.Test;
import services.CustomOrderDataService.*;
import ui.screens.customorders.CustomOrders.CartLine;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class OrderSetEditTest {
    private final CustomItemOption item=new CustomItemOption(1L,"Shirt","M","Red",null,
            "T-SHIRT","FIXED",BigDecimal.TEN,false,null,null,null,null,null);

    @Test void removingFirstCardAndAddingAnotherPreservesTheRetainedPieces(){
        var lines=new ArrayList<CartLine>();
        new OrderItemPicker.Choice(item,null,2,BigDecimal.TEN,"First").append(lines);
        new OrderItemPicker.Choice(item,null,1,BigDecimal.TEN,"Second").append(lines);
        var id=lines.get(2).identity().id();
        var print=new PrintAddonRequest(1L,"DTF",2L,"Front","FIXED_PRESET","Logo",1,new BigDecimal("500"));
        var cart=OrderPieces.assign(lines,Set.of(id),"front",print,Map.of(id,"Sam"));
        var file=Path.of("art.pdf");
        cart.get(2).pendingFiles().add(file);
        var edit=new OrderSetEdit(cart,List.of());
        assertEquals(2,edit.getRowCount());
        assertEquals(2,edit.getValueAt(0,4));
        assertEquals("Second",edit.getValueAt(1,5));
        edit.choices.remove(0);
        edit.removeRow(0);
        OrderItemPicker.addSet(edit.choices,edit,0,false);
        edit.setValueAt("Updated",0,5);
        edit.setValueAt("New",1,5);
        edit.setValueAt(2,1,4);
        assertEquals("Second",cart.get(2).request().orderInstructions());
        var result=edit.apply(cart,false);
        assertEquals(3,result.size());
        assertEquals(id,result.get(0).identity().id());
        assertEquals("Updated",result.get(0).request().orderInstructions());
        assertEquals("Sam",OrderPieces.text(result.get(0),0));
        assertEquals(List.of(file),result.get(0).pendingFiles());
        assertEquals(3,result.stream().map(l->l.identity().id()).distinct().count());
        for(var added:result.subList(1,3)){
            assertEquals("New",added.request().orderInstructions());
            assertEquals("",OrderPieces.text(added,0));
            assertEquals(List.of("front"),added.identity().prints());
        }
    }

    @Test void pricingIncludesPrintingAndKeepsPieceIdentityAndApproval(){
        var cart=new ArrayList<CartLine>();
        new OrderItemPicker.Choice(item,null,1,BigDecimal.TEN,"Small").append(cart);
        var id=cart.get(0).identity().id();
        var print=new PrintAddonRequest(1L,"DTF",2L,"Front","FIXED_PRESET","Logo",1,new BigDecimal("500"));
        var line=OrderPieces.assign(cart,Set.of(id),"front",print,Map.of(id,"Sam")).get(0);
        var payload=services.LanJson.create().toJsonTree(line.request()).getAsJsonObject();
        payload.addProperty("priceOverrideReason","Approved price");
        var updated=CustomOrders.reprice(line,payload,BigDecimal.valueOf(1000),BigDecimal.TEN);
        assertEquals(1350,updated.request().unitPrice().intValueExact());
        assertEquals("Approved price",updated.request().priceOverrideReason());
        assertEquals(line.identity(),updated.identity());
        assertEquals("Sam",OrderPieces.text(updated,0));
    }

    @Test void editingOneSetCanShrinkOrRemoveItWithoutTouchingOthers(){
        var cart=new ArrayList<CartLine>();
        new OrderItemPicker.Choice(item,null,3,BigDecimal.TEN,"Keep").append(cart);
        var edit=new OrderSetEdit(cart.subList(0,2),List.of());
        edit.setValueAt("1",0,4);
        var result=edit.apply(cart,false);
        assertSame(cart.get(0),result.get(0));
        assertSame(cart.get(2),result.get(1));
        edit.setValueAt("0",0,4);
        assertEquals(List.of(cart.get(2)),edit.apply(cart,false));
    }

    @Test void canAddAnUnselectedSizeWithoutReplacingExistingPieces(){
        var small=new VariantOption(1L,"S","S","Red","S","Red",null,BigDecimal.TEN);
        var large=new VariantOption(2L,"L","L","Red","L","Red",null,BigDecimal.valueOf(20));
        var cart=new ArrayList<CartLine>();
        new OrderItemPicker.Choice(item,small,1,BigDecimal.TEN,"Small").append(cart);
        var edit=new OrderSetEdit(cart,List.of(small,large));
        edit.setValueAt(2,1,4);
        var result=edit.apply(cart,false);
        assertSame(cart.get(0),result.get(0));
        assertEquals(large,result.get(1).variant());
        assertEquals(20,result.get(2).request().unitPrice().intValueExact());
    }
}

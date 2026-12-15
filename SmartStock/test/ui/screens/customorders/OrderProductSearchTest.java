package ui.screens.customorders;

import org.junit.jupiter.api.Test;
import services.CustomOrderDataService.*;
import services.LanApiClient;
import services.LanJson;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class OrderProductSearchTest {
    private final CustomItemOption shirt=new CustomItemOption(1L,"Shirt",null,"Red","SH-01","T-SHIRT","FIXED",
            BigDecimal.TEN,true,null,null,null,null,null);
    private final List<VariantOption> sizes=List.of(
            new VariantOption(11L,"Small","S","Red","S","Red","RED-S",BigDecimal.TEN),
            new VariantOption(12L,"Large","L","Red","L","Red","RED-L",BigDecimal.ONE));
    private final ItemSearchOption large=new ItemSearchOption(1L,12L,"Shirt / Large",null,true);

    @Test void exactIdentifierSurvivesLanSerializationAndOutranksText(){
        var json=LanJson.create();
        var server=new services.ServerCustomOrderDataService.ItemSearchOption(1L,12L,"Shirt / Large",null,true);
        assertEquals(large,json.fromJson(json.toJson(server),ItemSearchOption.class));
        var partial=new ItemSearchOption(1L,null,"Shirt");
        assertEquals(List.of(large),OrderProductSearch.matches(List.of(shirt),"123456",List.of(partial,large)));
        assertEquals(2,OrderProductSearch.matches(List.of(shirt),"123456",List.of(large,
                new ItemSearchOption(1L,11L,"Small",null,true))).size());
        assertEquals(1L,OrderProductSearch.matches(List.of(shirt),"sh 01",List.of()).get(0).customItemId());
    }

    @Test void enterResolvesBarcodeBeforeDebounceAndRescanIncrementsOnlyThatSize() throws Exception {
        var model=new DefaultTableModel(0,5);
        var choices=new ArrayList<OrderItemPicker.Choice>();
        var search=new AtomicReference<OrderProductSearch>();
        var codes=new ArrayList<String>();
        var first=new CountDownLatch(1);
        var second=new CountDownLatch(1);
        SwingUtilities.invokeAndWait(()->search.set(new OrderProductSearch(List.of(shirt),term->{
            codes.add(term);
            return List.of(large);
        },(product,id,scan)->{
            OrderItemPicker.addProduct(choices,model,product,sizes,id,scan);
            if(first.getCount()>0)first.countDown();else second.countDown();
        })));
        for(String code:List.of("012345678901","RED-L")){
            SwingUtilities.invokeAndWait(()->{
                search.get().query.setText(code);
                search.get().query.postActionEvent();
            });
            assertTrue((code.startsWith("0")?first:second).await(4,TimeUnit.SECONDS));
        }
        SwingUtilities.invokeAndWait(()->{
            assertEquals(List.of("012345678901","RED-L"),codes);
            assertEquals("",search.get().query.getText());
            assertEquals(2,model.getRowCount());
            assertEquals(0,model.getValueAt(0,4));
            assertEquals(2,model.getValueAt(1,4));
            assertEquals(BigDecimal.ONE,choices.get(1).price());
        });
    }

    @Test void parentScanDoesNotGuessSizeOrOverrideOtherQuantities(){
        var model=new DefaultTableModel(0,5);
        var choices=new ArrayList<OrderItemPicker.Choice>();
        OrderItemPicker.addProduct(choices,model,shirt,sizes,null,true);
        assertEquals(0,model.getValueAt(0,4));
        assertEquals(0,model.getValueAt(1,4));
        model.setValueAt("4",0,4);
        OrderItemPicker.addProduct(choices,model,shirt,List.of(),12L,true);
        assertEquals("4",model.getValueAt(0,4));
        assertEquals(1,model.getValueAt(1,4));
    }

    @Test void cartScanDistinguishesExactVariantsParentsAndSharedCodes()throws Exception{
        var absent=new LanApiClient.CatalogIdentifierLookup("NOT_FOUND","REDL",List.of());
        var match=OrderCartScan.resolve(absent,List.of(large),List.of(shirt),id->sizes);
        assertFalse(match.choose());
        var cart=new ArrayList<CustomOrders.CartLine>();
        match.options().get(0).choice().append(cart);
        assertEquals(1,cart.size());
        assertEquals(12L,cart.get(0).request().customVariantId());
        assertEquals(1,cart.get(0).request().unitPrice().intValueExact());
        var parent=new ItemSearchOption(1L,null,"Shirt",null,true);
        var options=OrderCartScan.resolve(absent,List.of(parent),List.of(shirt),id->sizes);
        assertTrue(options.choose());
        assertEquals(2,options.options().size());
        var cap=new LanApiClient.CatalogProduct(7,"Cap","M","","ABC",BigDecimal.TEN,"INVENTORY",null,6,
                null,null,null,null,"Blue",null,null,null);
        var stock=new LanApiClient.CatalogIdentifierLookup("MATCH","ABC",List.of(cap));
        assertTrue(OrderCartScan.resolve(stock,List.of(large),List.of(shirt),id->sizes).choose());
        var only=OrderCartScan.resolve(stock,List.of(),List.of(shirt),id->sizes);
        assertFalse(only.choose());
        assertEquals(cap,only.options().get(0).stock());
    }

    @Test void inventoryOnlyAutoSelectsUniqueRegularStock(){
        var stock=new LanApiClient.CatalogProduct(7,"Cap","M","","ABC",BigDecimal.TEN,"INVENTORY",null,6,
                null,null,null,null,"Blue",null,null,null);
        for(String status:List.of("MATCH","VARIANT_CHOICES","AMBIGUOUS")){
            var result=CustomOrderInventoryBatchPicker.inventoryMatches(new LanApiClient.CatalogIdentifierLookup(status,"ABC",List.of(stock)));
            assertEquals("MATCH".equals(status),result.exact());
            assertEquals(List.of(stock),result.products());
        }
    }
}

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
    @Test void billbookSetsKeepSeparateQuantitiesAndNotesWithoutPrinting() throws Exception {
        var books=new CustomItemOption(8L,"BILLBOOK",null,null,null,"SERVICE","FIXED",
                BigDecimal.TEN,true,null,null,null,null,null);
        var half=new VariantOption(201L,"CARBONLESS BILLBOOK","5.5X8.5",null,"5.5X8.5",null,null,new BigDecimal("1000"));
        var four=new VariantOption(203L,"CARBONLESS BILLBOOK (4 PER SHEET)",null,null,"8.5X11 (4 PER SHEET)",null,null,new BigDecimal("1500"));
        var model=new DefaultTableModel(0,6);
        var choices=new ArrayList<OrderItemPicker.Choice>();
        OrderItemPicker.addProduct(choices,model,books,List.of(half,four),null,false);
        model.setValueAt(6,0,4);
        model.setValueAt("Invoices",0,5);
        OrderItemPicker.addSet(choices,model,0,false);
        assertEquals(four,choices.get(2).variant());
        assertEquals(0,model.getValueAt(2,4));
        assertEquals("1000",model.getValueAt(1,3));
        assertEquals("",model.getValueAt(1,5));
        model.setValueAt("Receipts",1,5);
        var cart=new ArrayList<CustomOrders.CartLine>();
        for(int i=0;i<choices.size();i++){
            var c=choices.get(i);
            new OrderItemPicker.Choice(c.item(),c.variant(),(int)model.getValueAt(i,4),c.price(),
                    (String)model.getValueAt(i,5)).append(cart);
        }
        assertEquals(12,cart.size());
        assertTrue(cart.stream().allMatch(l->l.request().customVariantId()==201L&&l.request().unitPrice().intValueExact()==1000));
        assertTrue(cart.stream().allMatch(l->l.request().printCharge().signum()==0&&l.request().printAddons().isEmpty()));
        SwingUtilities.invokeAndWait(()->{
            var view=new OrderPieceTable(selected->{},(members,n)->fail());
            view.refresh(cart,false);
            assertEquals(3,view.table.getRowCount());
            assertEquals("5.5X8.5 — Invoices",view.table.getValueAt(1,1));
            assertEquals("5.5X8.5 — Receipts",view.table.getValueAt(2,1));
            for(int i=1;i<=2;i++)assertEquals(6,view.table.getValueAt(i,2));
            view.table.setRowSelectionInterval(2,2);
            var ids=view.highlighted().stream().map(l->l.identity().id()).collect(java.util.stream.Collectors.toSet());
            var edited=OrderPieces.withNotes(cart,ids,"Receipts 001–300");
            assertEquals(cart.subList(0,6),edited.subList(0,6));
            assertTrue(edited.subList(6,12).stream().allMatch(l->"Receipts 001–300".equals(l.request().orderInstructions())));
            assertEquals("Receipts 001–300",OrderPieces.another(edited.subList(6,12)).request().orderInstructions());
        });
    }

    private final CustomItemOption shirt=new CustomItemOption(1L,"Shirt",null,"Red","SH-01","T-SHIRT","FIXED",
            BigDecimal.TEN,true,null,null,null,null,null);
    private final List<VariantOption> sizes=List.of(
            new VariantOption(11L,"Small","S","Red","S","Red","RED-S",BigDecimal.TEN),
            new VariantOption(12L,"Large","L","Red","L","Red","RED-L",BigDecimal.ONE));
    private final ItemSearchOption large=new ItemSearchOption(1L,12L,"Shirt / Large",null,true);

    @Test void combinedSuggestionsPreserveSourceBrandAndVariant()throws Exception {
        var hit=new ItemSearchOption(1L,12L,"Shirt / Red / Gildan");
        var red=new LanApiClient.CatalogProduct(7,"Polo","M","","ABC",BigDecimal.TEN,"INVENTORY",null,6,
                "Russell",null,"Collared polo red Russell",null,"Red",null,null,null);
        var white=new LanApiClient.CatalogProduct(8,"Polo","M","","XYZ",BigDecimal.TEN,"INVENTORY",null,6,
                "Russell",null,"Collared polo white Russell",null,"White",null,null,null);
        var rows=OrderCartScan.suggestions("red",List.of(hit),List.of(white,red));
        assertEquals(2,rows.size());
        assertTrue(rows.get(0).label().contains("Gildan"));
        assertEquals(12L,rows.get(0).customVariantId());
        assertTrue(rows.get(1).label().contains("Russell"));
        assertEquals(red,OrderCartScan.selected(rows.get(1),List.of()).options().get(0).stock());
        assertEquals(List.of(hit),OrderProductSearch.matches(List.of(shirt),"red",List.of(hit)));
        assertTrue(OrderProductSearch.matches(List.of(shirt),"red",List.of()).isEmpty());
    }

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

    @Test void servicesAndNonInventoryCanBeScannedAndRepeatedWithoutStock() throws Exception {
        for (String type : List.of("SERVICE","NON_INVENTORY")) {
            var product=new LanApiClient.CatalogProduct(9,"Setup","","","ABC",BigDecimal.TEN,type,null,0,
                    null,null,null,null,null,null,null,null);
            var lookup=new LanApiClient.CatalogIdentifierLookup("MATCH","ABC",List.of(product));
            var match=OrderCartScan.resolve(lookup,List.of(),List.of(),id->List.of());
            assertEquals(product,match.options().get(0).stock());
            var selection=List.of(new CustomOrderInventoryBatch.Selection(product,2));
            CustomOrderInventoryBatch.validate(selection,id->fail("Unexpected stock check"));
            assertThrows(IllegalArgumentException.class,()->CustomOrderInventoryBatch.validate(
                    List.of(new CustomOrderInventoryBatch.Selection(product,0)),id->0));
            var units=CustomOrderInventoryBatch.expand(selection,List.of(),List.of(),"",BigDecimal.ZERO,"",null);
            assertEquals(2,units.size());
            assertEquals(type,units.get(0).item().productType());
            assertEquals(9,units.get(0).applied().request().inventoryProductId());
            assertEquals(10,units.get(0).applied().request().unitPrice().intValueExact());
        }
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

package ui.screens.customorders;

import org.junit.jupiter.api.Test;
import services.CustomOrderDataService.*;
import services.LanJson;
import ui.screens.customorders.CustomOrders.CartLine;
import java.math.BigDecimal;
import java.util.*;
import javax.swing.*;
import javax.swing.text.JTextComponent;
import static org.junit.jupiter.api.Assertions.*;

class OrderPiecesTest {
    private static java.util.stream.Stream<java.awt.Component> controls(java.awt.Container parent){
        return Arrays.stream(parent.getComponents()).flatMap(child->child instanceof java.awt.Container nested
                ?java.util.stream.Stream.concat(java.util.stream.Stream.of(child),controls(nested))
                :java.util.stream.Stream.of(child));
    }

    @Test void printControlsApplyAndEditOnlyTheCheckedPiece() throws Exception {
        SwingUtilities.invokeAndWait(()->{
            var cart=new ArrayList<>(List.of(piece("Large","Red"),piece("Large","Blue")));
            var selected=new ArrayList<>(List.of(cart.get(1)));
            var panel=new OrderPrintPanel(updated->{cart.clear();cart.addAll(updated);},
                    checked->{selected.clear();selected.addAll(checked);});
            panel.catalog(List.of(),List.of("Front"),true);
            panel.refresh(cart,false);
            panel.selected(selected);
            java.util.function.Function<String,JTextComponent> field=name->(JTextComponent)controls(panel)
                    .filter(c->c instanceof JLabel label&&name.equals(label.getText())).map(c->((JLabel)c).getLabelFor())
                    .findFirst().orElseThrow();
            java.util.function.Consumer<String> click=prefix->controls(panel)
                    .filter(c->c instanceof JButton b&&b.getText()!=null&&b.getText().startsWith(prefix))
                    .map(c->(JButton)c).findFirst().orElseThrow().doClick();
            field.apply("Material name").setText("Vinyl");
            field.apply("Price each (G$)").setText("200");
            field.apply("Wording or instructions").setText("Blue squad");
            click.accept("Apply to 1");
            assertFalse(panel.unfinished());
            assertTrue(OrderPieces.addons(cart.get(0).request()).isEmpty());
            assertEquals(1080,cart.get(1).request().unitPrice().intValueExact());
            panel.refresh(cart,false);
            click.accept("Edit");
            panel.selected(selected);
            assertEquals("Blue squad",field.apply("Wording or instructions").getText());
            field.apply("Wording or instructions").setText("Team B");
            click.accept("Save changes");
            assertEquals(1,OrderPieces.assignments(cart).size());
            assertEquals("Placement: Front | Team B",cart.get(1).request().printAddons().get(0).printDescription());
        });
    }
    private static CartLine piece(String size,String color){
        var request=LanJson.create().fromJson("""
                {"customItemId":5,"itemName":"Shirt","itemSize":"%s","itemColor":"%s","unitPrice":900,
                 "baseItemPrice":1000,"lineDiscountPercent":10,"printAddons":[]}
                """.formatted(size,color),OrderLineRequest.class);
        return new CartLine(request);
    }
    private final PrintAddonRequest front=new PrintAddonRequest(1L,"DTF",2L,"Front","FIXED_PRESET","Logo",1,new BigDecimal("500"));

    @Test void holdsMixedSourcesAndRestoresSharedPrintsAndPersonalization() throws Exception {
        var lines=new ArrayList<CartLine>();
        lines.add(piece("Large","Red"));
        var manual=new CustomItemOption(null,"Mug","11 oz","White",null,"SERVICE","FIXED",null,false,null,null,null,null,null);
        new OrderItemPicker.Choice(manual,null,2,new BigDecimal("800")).append(lines);
        var stock=new services.LanApiClient.CatalogProduct(7,"Cap","M","","ABC",BigDecimal.TEN,"INVENTORY",null,6,
                null,"cap.png",null,null,"Blue",null,null,null);
        var inventory=CustomOrderInventoryBatch.expand(List.of(new CustomOrderInventoryBatch.Selection(stock,2)),
                List.of(),List.of(),"",BigDecimal.ZERO,"",null);
        for(var u:inventory)lines.add(new CartLine(u.applied().request(),List.of(),u.item(),null));
        var supplied=CustomOrderCustomerItems.expand(List.of(new CustomOrderCustomerItems.Selection(UUID.randomUUID(),
                new services.CustomerSuppliedItem("Cap","Blue","M",""),2)),List.of(),List.of(),"",BigDecimal.ZERO,"",null,true);
        for(var u:supplied)lines.add(new CartLine(u.applied().request(),List.of(),u.item(),null));
        assertEquals(4,OrderPieces.group(lines).size());
        var checked=lines.stream().map(l->l.identity().id()).collect(java.util.stream.Collectors.toSet());
        var target=lines.get(5).identity().id();
        var printed=OrderPieces.assign(lines,checked,"logo",front,Map.of(target,"Jordan 10"));
        assertEquals("cap.png",printed.get(3).item().imageUrl());
        assertEquals(7,printed.get(3).request().inventoryProductId());
        var saved=printed.stream().map(l->new CustomOrderHeldDraft.Line(l.request(),l.item(),l.variant(),List.of(),
                l.setId(),l.personalization(),l.identity())).toList();
        var draft=new CustomOrderHeldDraft(null,false,false,"","","CARD","abc","500","",saved,List.of());
        var prepared=CustomOrderHoldTransfer.prepare(UUID.randomUUID().toString(),"Mixed",draft,Map.of());
        var gson=LanJson.create();
        var restored=gson.fromJson(gson.toJson(prepared.draft()),CustomOrderHeldDraft.class);
        var resumed=restored.lines().stream().map(l->new CartLine(l.request(),List.of(),l.item(),l.variant(),l.setId(),l.personalization(),l.identity())).toList();
        assertEquals(7,OrderPieces.assignments(resumed).iterator().next().lines().size());
        assertEquals("Jordan 10",OrderPieces.text(resumed.get(5),0));
        assertEquals(target,resumed.get(5).identity().id());
        var server=gson.fromJson(gson.toJson(resumed.get(5).request()),services.ServerCustomOrderDataService.OrderLineRequest.class);
        services.CustomerSuppliedItem.validate(server);
        assertEquals(BigDecimal.ZERO,server.baseItemPrice());
        assertEquals(new BigDecimal("500"),server.originalLineTotal());
        assertTrue(server.printAddons().get(0).printDescription().contains("Jordan 10"));
    }

    @Test void reviewSeparatesPersonalizedPiecesWithinEachSize(){
        var lines=List.of(piece("L","Red"),piece("S","Red"),piece("L","Red"),piece("L","Red"));
        assertTrue(OrderPieces.reviewPositions(lines).isEmpty());
        var printed=OrderPieces.assign(lines,Set.of(lines.get(2).identity().id()),"front",front,Map.of());
        var positions=OrderPieces.reviewPositions(printed);
        assertEquals("#1, #3",positions.get(printed.get(0).displayKey()));
        assertEquals("#2",positions.get(printed.get(2).displayKey()));
        assertEquals(2,positions.size());
    }

    @Test void groupsByColorSizeAndPieceAndRetainsIndependentPrints(){
        var a=piece("Large","Red");
        var b=piece("Large","Red");
        var s=piece("Small","Red");
        var blue=piece("Large","Blue");
        var lines=List.of(a,b,s,blue);
        var products=OrderPieces.group(lines);
        assertEquals(2,products.size());
        assertEquals(2,products.get(OrderPieces.variation(a).product()).size());
        assertEquals(2,products.get(OrderPieces.variation(a).product()).get(OrderPieces.variation(a)).size());
        var everyone=Set.of(a.identity().id(),b.identity().id(),s.identity().id(),blue.identity().id());
        var first=OrderPieces.assign(lines,everyone,"front",front,Map.of());
        var second=OrderPieces.assign(first,Set.of(a.identity().id(),b.identity().id()),"sleeve",front,Map.of(a.identity().id(),"Maya 07"));
        assertEquals(2,OrderPieces.assignments(second).size());
        assertEquals("1800",second.get(0).request().unitPrice().toPlainString());
        assertEquals("1350",second.get(3).request().unitPrice().toPlainString());
        assertTrue(second.get(0).request().printAddons().get(1).printDescription().contains("Maya 07"));
        assertEquals(front,second.get(1).request().printAddons().get(1));
        var added=OrderPieces.another(second.subList(0,2));
        assertFalse(everyone.contains(added.identity().id()));
        assertNull(added.personalization());
        assertEquals(List.of(front,front),added.request().printAddons());
        var third=OrderPieces.assign(second,Set.of(),"front",null,Map.of());
        assertEquals("Maya 07",OrderPieces.text(third.get(0),0));
        assertEquals("900",third.get(3).request().unitPrice().toPlainString());
        assertThrows(IllegalArgumentException.class,()->OrderPieces.assign(third,everyone,"back",front,Map.of(b.identity().id(),"x".repeat(501))));
        assertEquals(1,third.get(1).request().printAddons().size());
    }
}

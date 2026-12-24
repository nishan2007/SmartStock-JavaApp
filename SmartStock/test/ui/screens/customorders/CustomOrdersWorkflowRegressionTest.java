package ui.screens.customorders;

import org.junit.jupiter.api.Test;
import services.CustomOrderDataService.PrintMaterialOption;
import ui.design.DeckersPalette;

import javax.swing.*;
import javax.swing.plaf.basic.BasicButtonUI;
import java.awt.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CustomOrdersWorkflowRegressionTest {
    @Test
    void increasingOnePieceKeepsItsIdOnlyOnceAndLeavesOtherItemsAlone() {
        var request = new com.google.gson.Gson().fromJson("""
                {"itemName":"Mug","pricingType":"FIXED","unitPrice":100,"printAddons":[]}
                """, services.CustomOrderDataService.OrderLineRequest.class);
        var first = new CustomOrders.CartLine(request);
        var second = new CustomOrders.CartLine(request);
        var edited = new CustomOrders.CartLine(request);
        var extra = new CustomOrders.CartLine(request);
        var ids = new java.util.IdentityHashMap<CustomOrders.CartLine,Long>();
        ids.put(first,10L);
        ids.put(second,11L);
        var result = CustomOrders.replaceAmendmentPieces(List.of(first,second),List.of(edited,extra),0,false,ids);
        assertEquals(List.of(edited,extra,second),result);
        assertEquals(10L,ids.get(edited));
        assertFalse(ids.containsKey(extra));
        assertEquals(11L,ids.get(second));
    }

    @Test
    void savedOrderAllowsSingleLineQuantityButSizeSetsUseTheirBreakdown() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var panel = new CustomOrdersNewOrderTabPanel(new NoOpHandler());
            panel.configureAmendment("Edit", new JLabel(), () -> {}, () -> {}, () -> {});
            panel.setEditingLine(true);
            assertTrue(panel.lineQuantityField.isEnabled());
            assertEquals("1", panel.lineQuantityField.getText());
            panel.setEditingSet();
            assertFalse(panel.lineQuantityField.isEnabled());
        });
    }

    @Test
    void laterPaymentAcceptsFormattedAmountsAndRejectsEmptyOrNonpositiveAmounts() {
        assertEquals(new BigDecimal("15000.50"),CustomOrders.parseOrderPaymentAmount(" 15,000.50 "));
        for(String value:new String[]{"", "bad", "0", "-1"})
            assertThrows(IllegalArgumentException.class,()->CustomOrders.parseOrderPaymentAmount(value));
    }
    @Test
    void editingLineChangesActionAndCancelRestoresAdding() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var panel = new CustomOrdersNewOrderTabPanel(new NoOpHandler());
            panel.setEditingLine(true);
            assertEquals("Update Line", panel.addLineButton.getText());
            assertTrue(panel.cancelLineEditButton.isVisible());
            assertFalse(panel.lineQuantityField.isEnabled());
            panel.setEditingSet();
            assertEquals("Update Set", panel.addLineButton.getText());
            panel.setEditingLine(false);
            assertEquals("Add Line", panel.addLineButton.getText());
            assertFalse(panel.cancelLineEditButton.isVisible());
            assertTrue(panel.lineQuantityField.isEnabled());
        });
    }
    @Test
    void inventoryBatchUsesItsOwnActionsAndLocksSingleItemSelectors() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var panel = new CustomOrdersNewOrderTabPanel(new NoOpHandler());
            panel.setInventoryBatch(true);
            assertEquals("Add Items", panel.addLineButton.getText());
            assertEquals("Edit Inventory Selection...", panel.inventoryItemButton.getText());
            assertEquals("Cancel Items", panel.cancelLineEditButton.getText());
            assertTrue(panel.cancelLineEditButton.isVisible());
            assertFalse(panel.orderItemBox.isEnabled());
            assertFalse(panel.lineQuantityField.isEnabled());

            panel.setInventoryBatch(false);
            panel.setEditingLine(false);
            assertEquals("Add Line", panel.addLineButton.getText());
            assertTrue(panel.orderItemBox.isEnabled());
            assertTrue(panel.lineQuantityField.isEnabled());
        });
    }

    @Test
    void cartAndAmendmentsOpenTheSelectedSetsFromDoubleClickAndToolbar() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var edits=new ArrayList<List<CustomOrders.CartLine>>();
            var removed=new ArrayList<List<CustomOrders.CartLine>>();
            var panel=new CustomOrdersNewOrderTabPanel(new NoOpHandler(){
                @Override public void editPiece(List<CustomOrders.CartLine> lines){edits.add(lines);}
                @Override public void deletePieces(List<CustomOrders.CartLine> lines){removed.add(lines);}
            });
            var item=new services.CustomOrderDataService.CustomItemOption(1L,"Shirt","M","Red",null,"T-SHIRT","FIXED",
                    BigDecimal.TEN,false,null,null,null,null,null);
            var cart=new ArrayList<CustomOrders.CartLine>();
            new OrderItemPicker.Choice(item,null,2,BigDecimal.TEN,"A").append(cart);
            new OrderItemPicker.Choice(item,null,1,BigDecimal.TEN,"B").append(cart);
            panel.cartContents(cart,false,BigDecimal.valueOf(30));
            var buttons=new ArrayList<AbstractButton>();
            collectButtons(panel,buttons);
            assertTrue(buttons.stream().noneMatch(b->List.of("Item details","Edit Line","Back to order items","Edit notes","Edit sets")
                    .contains(String.valueOf(b.getText()))));
            var table=find(panel,OrderPieceTable.class).table;
            table.setSize(640,300);
            table.doLayout();
            var cell=table.getCellRect(0,1,true);
            for(int clicks=1;clicks<=2;clicks++)table.dispatchEvent(new java.awt.event.MouseEvent(table,
                    java.awt.event.MouseEvent.MOUSE_CLICKED,1,0,cell.x+80,cell.y+12,clicks,false,java.awt.event.MouseEvent.BUTTON1));
            assertEquals(List.of(cart),edits);
            panel.configureAmendment("Edit",new JLabel(),()->{},()->{},()->{});
            assertSame(table,find(panel,OrderPieceTable.class).table);
            table.setRowSelectionInterval(0,0);
            var editButtons=buttons.stream().filter(b->"Edit".equals(b.getText())).toList();
            assertEquals(1,editButtons.size());
            editButtons.get(0).doClick();
            assertEquals(List.of(cart,cart),edits);
            buttons.stream().filter(b->"Remove checked".equals(b.getText())).findFirst().orElseThrow().doClick();
            assertEquals(List.of(cart),removed);
        });
    }

    @Test
    void customerItemButtonsOpenTheSameDetailsAction() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            int[] clicks = {0};
            var panel = new CustomOrdersNewOrderTabPanel(new NoOpHandler() {
                @Override public void customerItem() { clicks[0]++; }
            });
            assertFalse(panel.editCustomerItemButton.isVisible());
            panel.customerItemButton.doClick();
            panel.editCustomerItemButton.setVisible(true);
            panel.editCustomerItemButton.doClick();
            assertEquals(2, clicks[0]);
        });
    }
    @Test
    void missingPaymentSelectionDoesNotCrashOrderTotalsOrCustomerNext() {
        assertFalse(CustomOrders.requiresPaymentReference(null));
        assertFalse(CustomOrders.requiresPaymentReference("CASH"));
        assertTrue(CustomOrders.requiresPaymentReference("CARD"));
        assertTrue(CustomOrders.requiresPaymentReference("CHEQUE"));
        assertTrue(CustomOrders.requiresPaymentReference("MMG"));
    }

    @Test
    void printAddonStateAndSelectorsAreReadyBeforeTheSheetIsOpened() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            CustomOrdersNewOrderTabPanel panel = new CustomOrdersNewOrderTabPanel(new NoOpHandler());

            assertEquals(Boolean.TRUE, panel.getClientProperty("SmartStock.preserveThemeColors"));
            assertNotNull(panel.printAddonModel);
            assertNotNull(panel.printAddonTable);

            @SuppressWarnings("unchecked")
            ListCellRenderer<Object> renderer =
                    (ListCellRenderer<Object>) panel.printMaterialBox.getRenderer();
            JList<Object> list = new JList<>();
            Component normal = renderer.getListCellRendererComponent(
                    list, new PrintMaterialOption(1L, "Vinyl"), 0, false, false);
            Color normalBackground = normal.getBackground();
            Color normalForeground = normal.getForeground();
            Component selected = renderer.getListCellRendererComponent(
                    list, new PrintMaterialOption(1L, "Vinyl"), 0, true, false);

            assertEquals(DeckersPalette.background(), panel.getBackground());
            assertEquals(DeckersPalette.fieldBackground(), normalBackground);
            assertEquals(DeckersPalette.text(), normalForeground);
            assertEquals(new Color(29, 78, 216), selected.getBackground());
            assertEquals(Color.WHITE, selected.getForeground());
        });
    }

    @Test
    void paymentMethodsAreSelectableAndClearlyHighlighted() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RecordingHandler handler = new RecordingHandler();
            CustomOrdersNewOrderTabPanel panel = new CustomOrdersNewOrderTabPanel(handler);

            panel.cardPaymentButton.doClick();

            assertTrue(panel.cardPaymentButton.isSelected());
            assertFalse(panel.cashPaymentButton.isSelected());
            assertEquals("CARD", handler.selectedPaymentMethod);
            assertEquals(new Color(29, 78, 216), panel.cardPaymentButton.getBackground());
            assertEquals(Color.WHITE, panel.cardPaymentButton.getForeground());
        });
    }

    @Test
    void paletteButtonsUseADelegateThatPaintsTheirBackgroundOnWindows() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            CustomOrdersNewOrderTabPanel panel = new CustomOrdersNewOrderTabPanel(new NoOpHandler());
            // Window theme refresh replaces delegates before applying preserved colors.
            SwingUtilities.updateComponentTreeUI(panel);
            try {
                var apply = ui.helpers.ThemeManager.class.getDeclaredMethod("applyToComponent", Component.class);
                apply.setAccessible(true);
                apply.invoke(null, panel);
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
            List<AbstractButton> buttons = new ArrayList<>();
            collectButtons(panel, buttons);

            for (String label : List.of("Edit", "Files", "Remove checked", "Clear Order", "Back", "Review order")) {
                AbstractButton button = buttons.stream().filter(candidate -> label.equals(candidate.getText()))
                        .findFirst().orElseThrow(() -> new AssertionError("Missing button: " + label));
                assertTrue(button.getUI() instanceof BasicButtonUI, label + " must paint its configured background");
                assertFalse(button.getForeground().equals(button.getBackground()), label + " text must remain visible");
            }
        });
    }

    @Test
    void customOrderMoneyUsesWholeGuyanaDollars() {
        assertEquals("101", CustomOrders.money(new BigDecimal("100.50")));
        assertEquals(new BigDecimal("100"), CustomOrders.wholeDollar(
                new JTextField("100.00"), "upfront payment", true));
        assertThrows(IllegalArgumentException.class, () -> CustomOrders.wholeDollar(
                new JTextField("100.50"), "upfront payment", true));
    }

    @Test void confirmationKeepsCustomerDueDateAndPaymentTogether() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var panel=new CustomOrdersNewOrderTabPanel(new NoOpHandler(){
                @Override public void fillPayment(boolean full){assertFalse(full);}
            });
            panel.customerInfoPanel.restoreDraft(new CustomerInfoPanel.Draft(
                    new services.CustomOrderDataService.CustomerOption(4,"Maya Singh","+5927058194","C-1042","maya@example.com",false,false,null,false),
                    "Maya Singh","+5927058194","C-1042","maya@example.com",false));
            var shirts=new ArrayList<CustomOrders.CartLine>();
            var shirt=new services.CustomOrderDataService.CustomItemOption(1L,"T-shirt","Large","Red",null,"T-SHIRT","FIXED",
                    new BigDecimal("1000"),false,null,null,null,null,null);
            new OrderItemPicker.Choice(shirt,null,12,shirt.fixedPrice()).append(shirts);
            panel.cartContents(shirts,false,new BigDecimal("12000"));
            var buttons=new ArrayList<AbstractButton>();
            collectButtons(panel,buttons);
            java.util.function.Consumer<String> click=label->buttons.stream().filter(b->label.equals(b.getText()))
                    .findFirst().orElseThrow().doClick();
            click.accept("Review order");
            panel.reviewLineCountLabel.setText("Order review · 12 pieces");
            panel.reviewOrderTotalLabel.setText("Order Total: $12,000");
            panel.reviewMinimumDepositLabel.setText("Minimum Deposit Required: $6,000");
            panel.reviewLineModel.addElement(new CustomOrdersNewOrderTabPanel.ReviewRow("T-shirt / Small / Red × 2","G$2,000","Custom · G$1,000 base\nPrint add-ons: DTF / Front / TEAM RED"));
            panel.reviewLineModel.addElement(new CustomOrdersNewOrderTabPanel.ReviewRow("T-shirt / Large / Red × 3","G$3,000","Custom · G$1,000 base\nPrint add-ons: DTF / Front / TEAM RED"));
            panel.reviewLineModel.addElement(new CustomOrdersNewOrderTabPanel.ReviewRow("T-shirt / Medium / Blue × 4","G$4,000","Custom · G$1,000 base\nPrint add-ons: DTF / Front / TEAM BLUE"));
            panel.reviewLineModel.addElement(new CustomOrdersNewOrderTabPanel.ReviewRow("T-shirt / Large / Blue × 3","G$3,000","Custom · G$1,000 base\nPrint add-ons: DTF / Front / TEAM BLUE"));
            if(Boolean.getBoolean("smartstock.preview.orders"))for(int w:new int[]{1320,1000,760}){
                panel.setSize(w,650);
                for(int i=0;i<4;i++)layoutTree(panel);
                var image=new java.awt.image.BufferedImage(w,650,java.awt.image.BufferedImage.TYPE_INT_RGB);
                var g=image.createGraphics();panel.printAll(g);g.dispose();
                try {javax.imageio.ImageIO.write(image,"png",new java.io.File("target/review-"+w+".png"));}
                catch(java.io.IOException ex){throw new AssertionError(ex);}
            }
            click.accept("Continue to confirmation");
            click.accept("In 7 days");
            assertTrue(panel.dueDateEnabledBox.isSelected());
            assertEquals(java.time.LocalDate.now(ui.helpers.StoreTimeZoneHelper.getStoreZone()).plusDays(7),panel.dueDateField.getSelectedDate());
            panel.cashPaymentButton.doClick();
            panel.paymentOptions(false,false,true,true);
            panel.upfrontPaymentField.setText("6000");
            panel.paymentTotalLabel.setText("Order total   G$12,000");
            panel.balanceDueLabel.setText("Balance due   G$6,000");
            panel.paymentMinimumDepositLabel.setText("Minimum deposit   G$6,000");
            panel.orderNotesArea.setText("Collect after 2 pm");
            for (int w:new int[]{1320,1900,1000,760}) {
                int height=w==1900?935:650;
                panel.setSize(w,height);
                for(int i=0;i<5;i++) layoutTree(panel);
                var workspace=(OrderWorkspaceLayout)SwingUtilities.getAncestorOfClass(OrderWorkspaceLayout.class,panel.balanceDueLabel);
                if(w==1900){
                    assertEquals(workspace.getParent().getHeight(),workspace.getHeight());
                    assertEquals(workspace.getHeight(),workspace.getComponent(0).getHeight());
                    assertEquals(workspace.getHeight(),workspace.getComponent(1).getHeight());
                    assertTrue(panel.orderNotesArea.getHeight()>300);
                    var list=find((Container)workspace.getComponent(1),JList.class);
                    assertEquals(panel.reviewLineModel,list.getModel());
                    assertTrue(list.getHeight()>200);
                    var balance=SwingUtilities.convertRectangle(panel.balanceDueLabel.getParent(),panel.balanceDueLabel.getBounds(),workspace);
                    assertTrue(workspace.getHeight()-balance.getMaxY()<30);
                }
                if(w==760)assertTrue(workspace.getComponent(1).getY()>=workspace.getComponent(0).getHeight());
                assertTrue(panel.upfrontPaymentField.getWidth()>100);
                assertTrue(panel.customerInfoPanel.getWidth()>200);
                assertTrue(panel.paymentTotalLabel.getWidth()>200);
                assertTrue(panel.balanceDueLabel.getWidth()>200);
                assertTrue(panel.dueDateField.getWidth()>=90);
                if (Boolean.getBoolean("smartstock.preview.orders")) {
                    var image=new java.awt.image.BufferedImage(w,height,java.awt.image.BufferedImage.TYPE_INT_RGB);
                    var g=image.createGraphics();
                    panel.printAll(g);
                    g.dispose();
                    try {javax.imageio.ImageIO.write(image,"png",new java.io.File("target/confirm-"+w+".png"));}
                    catch(java.io.IOException e){throw new AssertionError(e);}
                }
            }
            click.accept("Back");
            click.accept("Continue to confirmation");
            assertEquals("6000",panel.upfrontPaymentField.getText());
            assertEquals("Collect after 2 pm",panel.orderNotesArea.getText());
            assertEquals(4,panel.customerInfoPanel.getSelectedCustomer().customerId());
        });
    }

    private static void layoutTree(Container parent) {
        parent.doLayout();
        for (Component child:parent.getComponents()) if(child instanceof Container c && c.isVisible())layoutTree(c);
    }

    @Test void headerQueuesRepeatedScansAndShowsQuickPicksOnCart() throws Exception {
        var added=new java.util.concurrent.CountDownLatch(2);
        var calls=new ArrayList<String>();
        SwingUtilities.invokeAndWait(()->{
            var panel=new CustomOrdersNewOrderTabPanel(new NoOpHandler(){
                @Override public void quickPicks(){calls.add("Quick Picks");}
                @Override public OrderCartScan.Result lookupScan(String code){
                    var item=new services.CustomOrderDataService.CustomItemOption(1L,"Cap","M","Red",code,"CAP","FIXED",
                            BigDecimal.TEN,false,null,null,null,null,null);
                    return new OrderCartScan.Result(List.of(new OrderCartScan.Match(item,null,null)),false);
                }
                @Override public void addScan(OrderCartScan.Match result){
                    calls.add(result.item().sku());
                    added.countDown();
                }
            });
            var scan=find(panel,OrderCartScan.class);
            var buttons=new ArrayList<AbstractButton>();
            collectButtons(scan.getParent().getParent(),buttons);
            buttons.stream().filter(b->"Quick Picks".equals(b.getText())).findFirst().orElseThrow().doClick();
            for(int i=0;i<2;i++){
                scan.field.setText("001234");
                scan.field.postActionEvent();
                assertEquals("",scan.field.getText());
            }
            assertTrue(panel.scanPending());
        });
        assertTrue(added.await(5,java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(List.of("Quick Picks","001234","001234"),calls);
    }

    @Test void orderBuilderStartsExpandedToSizesAndSelectionSurvivesCollapse() throws Exception {
        SwingUtilities.invokeAndWait(()->{
            var panel=new CustomOrdersNewOrderTabPanel(new NoOpHandler());
            var lines=new ArrayList<CustomOrders.CartLine>();
            int id=0;
            for(String color:List.of("Red","Blue")){
                var item=new services.CustomOrderDataService.CustomItemOption((long)++id,"T-shirt",null,color,null,"T-SHIRT","FIXED",
                        new BigDecimal("1000"),true,null,null,null,null,null);
                for(String size:List.of(color.equals("Red")?"Small":"Medium","Large")){
                    var variant=new services.CustomOrderDataService.VariantOption((long)++id,size,size,color,size,color,null,new BigDecimal("1000"));
                    new OrderItemPicker.Choice(item,variant,size.equals("Large")?3:size.equals("Small")?2:4,variant.fixedPrice()).append(lines);
                }
            }
            panel.cartContents(lines,false,new BigDecimal("12000"));
            var table=find(panel,OrderPieceTable.class);
            assertNotNull(table);
            assertEquals(6,table.table.getRowCount());
            assertEquals(12,table.checked().size());
            var quick=find(table,javax.swing.JComboBox.class);
            quick.setSelectedItem("All Red, Large");
            assertEquals(3,table.checked().size());
            assertTrue(table.checked().stream().allMatch(line->"Large".equals(line.request().itemSize())&&
                    "Red".equals(line.request().itemColor())));
            table.choose(List.of());
            table.table.setRowSelectionInterval(0,0);
            table.table.getActionMap().get("SPACE").actionPerformed(null);
            assertEquals(5,table.checked().size());
            table.table.setRowSelectionInterval(2,2);
            table.table.getActionMap().get("ENTER").actionPerformed(null);
            assertEquals(9,table.table.getRowCount());
            table.table.setRowSelectionInterval(4,4);
            table.table.getActionMap().get("SPACE").actionPerformed(null);
            assertEquals(4,table.checked().size());
            table.table.setRowSelectionInterval(2,2);
            table.table.getActionMap().get("ENTER").actionPerformed(null);
            assertEquals(4,table.checked().size());
            table.choose(lines);
            find(panel,OrderPrintPanel.class).catalog(List.of(),List.of("Front","Back"),true);
            for(int w:new int[]{1320,1900,1000,760}){
                int height=w==1900?935:650;
                panel.setSize(w,height);
                for(int i=0;i<4;i++)layoutTree(panel);
                assertTrue(table.table.getWidth()>380);
                var workspace=(OrderWorkspaceLayout)SwingUtilities.getAncestorOfClass(OrderWorkspaceLayout.class,table);
                if(w==1900){
                    assertEquals(workspace.getParent().getHeight(),workspace.getHeight());
                    assertEquals(workspace.getHeight(),workspace.getComponent(0).getHeight());
                    assertEquals(workspace.getHeight(),workspace.getComponent(1).getHeight());
                    assertTrue(table.table.getParent().getHeight()>550);
                    assertTrue(find(find(panel,OrderPrintPanel.class),JTextArea.class).getHeight()>100);
                }
                if(w==760)assertTrue(workspace.getComponent(1).getY()>=workspace.getComponent(0).getHeight());
                if(Boolean.getBoolean("smartstock.preview.orders")){
                    var image=new java.awt.image.BufferedImage(w,height,java.awt.image.BufferedImage.TYPE_INT_RGB);
                    var g=image.createGraphics();panel.printAll(g);g.dispose();
                    try {javax.imageio.ImageIO.write(image,"png",new java.io.File("target/order-"+w+".png"));}
                    catch(java.io.IOException ex){throw new AssertionError(ex);}
                }
            }
        });
    }
    private static <T> T find(Container p,Class<T> type){
        if(type.isInstance(p))return type.cast(p);
        for(Component c:p.getComponents())if(c instanceof Container container){
            T found=find(container,type);
            if(found!=null)return found;
        }
        return null;
    }

    private static void collectButtons(Container container, List<AbstractButton> buttons) {
        for (Component child : container.getComponents()) {
            if (child instanceof AbstractButton button) buttons.add(button);
            if (child instanceof Container nested) collectButtons(nested, buttons);
        }
    }

    private static class NoOpHandler implements CustomOrdersNewOrderTabPanel.Handler {
        @Override public void orderItemChanged() { }
        @Override public void orderLookup() { }
        @Override public void variantChanged() { }
        @Override public void printMaterialChanged() { }
        @Override public void printPresetChanged() { }
        @Override public Runnable printLineCountChanged() { return () -> { }; }
        @Override public void addPrintAddon() { }
        @Override public void removePrintAddon() { }
        @Override public Runnable areaChanged() { return () -> { }; }
        @Override public void addPlacement() { }
        @Override public void addOrderLine() { }
        @Override public void removeOrderLine() { }
        @Override public void editLineDiscount() { }
        @Override public void cartSelectionChanged() { }
        @Override public void selectPaymentMethod(String method) { }
        @Override public Runnable upfrontChanged() { return () -> { }; }
        @Override public boolean canLeaveStep(int step) { return true; }
        @Override public void enterStep(int step) { }
        @Override public void saveOrder(boolean printOrderSlip) { }
        @Override public void clearOrder() { }
    }

    private static final class RecordingHandler extends NoOpHandler {
        private String selectedPaymentMethod;

        @Override public void selectPaymentMethod(String method) {
            selectedPaymentMethod = method;
        }
    }
}

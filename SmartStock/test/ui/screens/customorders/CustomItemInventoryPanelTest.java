package ui.screens.customorders;

import com.google.gson.*;
import services.LanCustomOrderCatalogAdminService.State;
import services.LanJson;
import javax.swing.*;
import java.awt.event.MouseEvent;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CustomItemInventoryPanelTest {
    @Test void printTypesAreInheritedAndIndependentOfTheWebsiteGroup() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var state = LanJson.create().fromJson("""
                {"items":[{"itemId":1,"name":"Polo","active":true,"isShirt":true,"hasVariants":true,
                    "shirtDesignerConfig":{"fabric":"NORMAL"},"variants":[{"variantId":11,"itemId":1,"name":"M","active":true}]},
                    {"itemId":2,"name":"Cup","active":true,"variants":[]}],
                 "printTypes":{"1":["HTV","EMBROIDERY"],"2":["SUBLIMATION"]},"materials":[],"presets":[],"placements":[]}
                """, State.class);
            var panel = new CustomItemInventoryPanel(null, () -> {}, (a,b) -> {}, id -> {});
            panel.setState(state);
            panel.methods.setSelectedItem("Embroidery");
            assertEquals(1, panel.table.getRowCount());
            toggle(panel);
            var model = panel.table.getModel();
            assertTrue(model.isCellEditable(0,25));
            assertFalse(model.isCellEditable(1,25));
            var next = new PrintTypePicker.Selection(java.util.Set.of(
                    services.CustomPrintType.LASER,services.CustomPrintType.TRANSFER_PAPER));
            model.setValueAt(next,0,25);
            assertEquals(next,model.getValueAt(1,25));
            var staged = panel.staged("I:1");
            assertEquals(next.types(),services.CustomPrintType.read(staged));
            assertTrue(staged.get("isShirt").getAsBoolean());
            assertEquals("NORMAL",staged.getAsJsonObject("shirtDesignerConfig").get("fabric").getAsString());
            assertEquals("Shirts",model.getValueAt(0,15));
            assertTrue(model.isCellEditable(0,18));
            panel.methods.setSelectedItem("Laser Engraving");
            assertEquals(2,panel.table.getRowCount());
            panel.methods.setSelectedItem("Embroidery");
            assertEquals(0,panel.table.getRowCount());
        });
    }

    @Test void stationeryIncludesCardsAndBillBooksWhileCardsRemainSelectable() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var state = LanJson.create().fromJson("""
                {"customCategories":[{"id":"s","name":"Business Stationery"}],"items":[
                  {"itemId":1,"name":"Cards","isBusinessCards":true,"active":true,"variants":[]},
                  {"itemId":2,"name":"Bill book","customCategoryId":"s","active":true,"variants":[]},
                  {"itemId":3,"name":"Mug","active":true,"variants":[]}
                ],"materials":[],"presets":[],"placements":[]}
                """, State.class);
            var panel = new CustomItemInventoryPanel(null, () -> {}, (action, input) -> {}, id -> {});
            panel.setState(state);
            panel.categories.setSelectedItem("Business Stationery");
            assertEquals(2, panel.table.getRowCount());
            panel.categories.setSelectedItem("Business Cards");
            assertEquals(1, panel.table.getRowCount());
            assertEquals("Cards", panel.table.getModel().getValueAt(0, 0));
        });
    }

    @Test void classificationFiltersUseTheParentTypeAndCategoryAndTheEffectiveVariantBrand() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var state = LanJson.create().fromJson("""
                {"items":[
                  {"itemId":1,"name":"Polo","itemType":"Shirt","brand":"Gildan","isShirt":true,
                   "active":true,"hasVariants":true,"variants":[
                     {"variantId":11,"itemId":1,"name":"Inherited brand","active":true},
                     {"variantId":12,"itemId":1,"name":"Override brand","brand":"Russell","active":true}]},
                  {"itemId":2,"name":"Mug","itemType":"Mug","brand":"Russell","active":true,"variants":[]}
                ],"materials":[],"presets":[],"placements":[]}
                """, State.class);
            var panel = new CustomItemInventoryPanel(null, () -> {}, (action, input) -> {}, id -> {});
            panel.setState(state);
            panel.itemTypes.setSelectedItem("Shirt");
            panel.brands.setSelectedItem("Russell");
            assertEquals(2, panel.table.getRowCount());
            assertEquals("    Override brand", panel.table.getModel().getValueAt(1, 0));
            panel.itemTypes.setSelectedIndex(0);
            assertEquals(3, panel.table.getRowCount());
            panel.categories.setSelectedItem("Shirts");
            panel.brands.setSelectedItem("Gildan");
            assertEquals(2, panel.table.getRowCount());
            assertEquals("    Inherited brand", panel.table.getModel().getValueAt(1, 0));
        });
    }

    @Test void typingColorAndBrandNarrowsCollaredShirtsToMatchingVariants() throws Exception {
        SwingUtilities.invokeAndWait(()->{
            var state=LanJson.create().fromJson("""
                {"items":[{"itemId":1,"name":"Collared shirt","color":"Red","brand":"Gildan","active":true,"hasVariants":true,"variants":[
                  {"variantId":11,"itemId":1,"name":"Small","size":"S","active":true},
                  {"variantId":12,"itemId":1,"name":"Large","size":"L","color":"White","brand":"Russell","active":true}
                ]}],"materials":[],"presets":[],"placements":[]}
                """,State.class);
            var panel=new CustomItemInventoryPanel(null,()->{},(a,b)->{},id->{});panel.setState(state);
            for(String query:java.util.List.of("re","red","red gil","gil red shirt")){
                panel.search.setText(query);
                assertEquals(2,panel.table.getRowCount(),query);
                assertEquals("Red",panel.table.getModel().getValueAt(0,2));
                assertEquals("    Small",panel.table.getModel().getValueAt(1,0));
            }
            panel.search.setText("white gil");assertEquals(0,panel.table.getRowCount());
            panel.search.setText("russ wh");assertEquals(2,panel.table.getRowCount());
            assertEquals("    Large",panel.table.getModel().getValueAt(1,0));
        });
    }

    @Test void variantIdentifiersRevealOnlyMatchingChildAndKeepParentContext()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            var state=LanJson.create().fromJson("""
                {"items":[{"itemId":1,"name":"Cotton shirt","active":true,"hasVariants":true,"extraBarcodes":["PARENT-ALT"],"variants":[
                  {"variantId":11,"itemId":1,"name":"Blue","sku":"BLUE-S-0042","barcode":"12345678","extraBarcodes":["ALT-777"],"active":true},
                  {"variantId":12,"itemId":1,"name":"Red","sku":"RED-L-0043","barcode":"87654321","active":true}
                ]}],"materials":[],"presets":[],"placements":[]}
                """,State.class);
            var panel=new CustomItemInventoryPanel(null,()->{},(a,b)->{},id->{});panel.setState(state);
            for(String query:java.util.List.of("BLUE-S-0042","blues0042","1234-5678","ALT777","cotton BLUE-S-0042")){
                panel.search.setText(query);assertEquals(2,panel.table.getRowCount(),query);
                assertEquals("    Blue",panel.table.getModel().getValueAt(1,0),query);
            }
            panel.search.setText("PARENT-ALT");assertEquals(3,panel.table.getRowCount());
            panel.search.setText("unknown-code");assertEquals(0,panel.table.getRowCount());
        });
    }

    @Test void categoryDropdownReplacesPreviousCategoryAndDisablesShirtControls()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            var state=LanJson.create().fromJson("""
                {"items":[{"itemId":1,"name":"Item","active":true,"isShirt":true,"variants":[]}],"materials":[],"presets":[],"placements":[]}
                """,State.class);
            var panel=new CustomItemInventoryPanel(null,()->{},(a,b)->{},id->{});panel.setState(state);
            var model=panel.table.getModel();assertEquals("Website group",model.getColumnName(15));assertEquals("Print types",model.getColumnName(25));assertEquals(26,model.getColumnCount());
            assertTrue(model.isCellEditable(0,18));model.setValueAt(services.CustomItemCategory.LASER,0,15);
            assertFalse(panel.staged("I:1").get("isShirt").getAsBoolean());assertTrue(panel.staged("I:1").get("isLaser").getAsBoolean());assertFalse(model.isCellEditable(0,18));
            model.setValueAt(services.CustomItemCategory.BUSINESS_CARDS,0,15);
            assertFalse(panel.staged("I:1").get("isLaser").getAsBoolean());assertTrue(panel.staged("I:1").get("isBusinessCards").getAsBoolean());
            model.setValueAt(services.CustomItemCategory.NONE,0,15);assertFalse(panel.staged("I:1").get("isBusinessCards").getAsBoolean());
        });
    }

    @Test void shirtDropdownsStageParentSettingsAndDisablePoloNeckline()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            var state=LanJson.create().fromJson("{\"items\":[{\"itemId\":1,\"name\":\"Shirt\",\"active\":true,\"isShirt\":true,\"variants\":[]}],\"materials\":[],\"presets\":[],\"placements\":[]}",State.class);
            var panel=new CustomItemInventoryPanel(null,()->{},(a,b)->{},id->{});panel.setState(state);
            var model=panel.table.getModel();assertTrue(model.isCellEditable(0,18));assertTrue(panel.table.getColumnModel().getColumn(panel.table.convertColumnIndexToView(19)).getCellEditor() instanceof DefaultCellEditor);
            model.setValueAt(true,0,18);model.setValueAt("Dry-fit",0,19);model.setValueAt("Polo",0,20);
            var config=panel.staged("I:1").getAsJsonObject("shirtDesignerConfig");assertTrue(config.get("websiteEnabled").getAsBoolean());assertEquals("DRY_FIT",config.get("fabric").getAsString());assertEquals("COLLARED",config.get("shirtType").getAsString());assertFalse(model.isCellEditable(0,21));assertEquals("",model.getValueAt(0,21));
            model.setValueAt("T-shirt",0,20);assertTrue(model.isCellEditable(0,21));model.setValueAt("V-neck",0,21);assertEquals("V",panel.staged("I:1").getAsJsonObject("shirtDesignerConfig").get("neckline").getAsString());
        });
    }
    @Test void searchMatchesVisibleValuesAndCombinedParentVariantTerms()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            var state=LanJson.create().fromJson("""
                {"items":[{"itemId":1,"name":"Cotton Shirt","active":true,"hasVariants":true,"variants":[{"variantId":11,"itemId":1,"name":"Small","color":"Blue","active":true},{"variantId":12,"itemId":1,"name":"Large","color":"Red","active":true}]},{"itemId":2,"name":"Mug","active":true,"variants":[]}],"materials":[],"presets":[],"placements":[]}
                """,State.class);
            var panel=new CustomItemInventoryPanel(null,()->{},(a,b)->{},id->{});panel.setState(state);
            panel.search.setText(" SHIRT   blue ");assertEquals(2,panel.table.getRowCount());
            assertTrue(panel.table.getValueAt(1,0).toString().contains("Small"));
            panel.search.setText("name");assertEquals(0,panel.table.getRowCount());
            panel.search.setText("red");assertEquals(2,panel.table.getRowCount());
            assertTrue(panel.table.getValueAt(1,0).toString().contains("Large"));
            panel.search.setText("");assertEquals(2,panel.table.getRowCount());
        });
    }
    @Test void shirtFlagIsEditableOnParentInheritedAndFilterable()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            var state=LanJson.create().fromJson("""
                {"items":[{"itemId":1,"name":"Cotton","active":true,"isShirt":true,"hasVariants":true,"variants":[{"variantId":11,"itemId":1,"name":"M","active":true}]},{"itemId":2,"name":"Mug","active":true,"variants":[]}],"materials":[],"presets":[],"placements":[]}
                """,State.class);
            var panel=new CustomItemInventoryPanel(null,()->{},(a,b)->{},id->{});panel.setState(state);
            panel.shirtsOnly.doClick();assertEquals(1,panel.table.getRowCount());toggle(panel);
            int shirt=panel.table.convertColumnIndexToView(15);assertEquals("Shirts",panel.table.getValueAt(1,shirt));assertFalse(panel.table.isCellEditable(1,shirt));
            panel.table.setValueAt("None / Other",0,shirt);assertFalse(panel.staged("I:1").get("isShirt").getAsBoolean());assertEquals("None / Other",panel.table.getValueAt(1,shirt));
            panel.shirtsOnly.doClick();panel.shirtsOnly.doClick();assertEquals(0,panel.table.getRowCount());
        });
    }
    @Test void descriptionFollowsNameAndTemplateSizesCanBeShownWithInheritance()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            String source="""
                {"items":[{"itemId":1,"name":"Shirt","description":"Cotton shirt","active":true,"hasVariants":true,
                "templateWidth":10.00,"templateHeight":12.00,"templateUnit":"IN","variants":[
                  {"variantId":1,"itemId":1,"name":"Inherited","active":true},
                  {"variantId":2,"itemId":1,"name":"Override","active":true,"templateWidth":8,"templateHeight":9,"templateUnit":"CM"}
                ]}],"materials":[],"presets":[],"placements":[]}
                """;
            var panel=new CustomItemInventoryPanel(null,()->{},(action,row)->{},id->{});
            panel.setState(LanJson.create().fromJson(source,State.class));
            assertEquals("Description",panel.table.getColumnName(1));
            assertEquals("Cotton shirt",panel.table.getValueAt(0,1));
            int template=panel.table.convertColumnIndexToView(14);
            assertEquals(0,panel.table.getColumnModel().getColumn(template).getMaxWidth());
            panel.showTemplate.doClick();
            assertTrue(panel.table.getColumnModel().getColumn(template).getMaxWidth()>0);
            assertEquals("10 × 12 IN, 8 × 9 CM",panel.table.getValueAt(0,template));
            toggle(panel);
            assertEquals("10 × 12 IN",panel.table.getValueAt(1,template));
            assertEquals("8 × 9 CM",panel.table.getValueAt(2,template));
            var dimensions=panel.table.getModel();
            assertEquals("Template Width",dimensions.getColumnName(22));
            assertEquals("Template Height",dimensions.getColumnName(23));
            assertEquals("10 IN",dimensions.getValueAt(0,22));
            assertEquals("12 IN",dimensions.getValueAt(1,23));
            assertEquals("8 CM",dimensions.getValueAt(2,22));
            assertEquals("9 CM",dimensions.getValueAt(2,23));
            assertTrue(panel.table.getColumnModel().getColumn(panel.table.convertColumnIndexToView(22)).getMaxWidth()>0);

            panel.table.setValueAt("New description",0,1);
            assertEquals("New description",panel.staged("I:1").get("description").getAsString());
            assertEquals("New description",panel.table.getValueAt(1,1));
            assertFalse(panel.table.isCellEditable(1,1));
            panel.showTemplate.doClick();
            assertEquals(0,panel.table.getColumnModel().getColumn(template).getMaxWidth());
        });
    }
    @Test void parentSummarizesDistinctAttributesAndTracksUnsavedVariantEdits()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            String source="""
                {"items":[{"itemId":1,"name":"Shirt","brand":"SPORTS","active":true,"hasVariants":true,"variants":[
                  {"variantId":1,"itemId":1,"name":"Small","size":"S","color":"Black","brand":"","active":true},
                  {"variantId":2,"itemId":1,"name":"Large","size":"L","color":"Black","brand":"SPORTS","active":true},
                  {"variantId":3,"itemId":1,"name":"Large copy","size":"L","color":"black","brand":"sports","active":true}
                ]}],"materials":[],"presets":[],"placements":[]}
                """;
            var panel=new CustomItemInventoryPanel(null,()->{},(action,row)->{},id->{});
            panel.setState(LanJson.create().fromJson(source,State.class));
            assertEquals("S, L",panel.table.getValueAt(0,panel.table.convertColumnIndexToView(1)));
            assertEquals("Black",panel.table.getValueAt(0,panel.table.convertColumnIndexToView(2)));
            assertEquals("SPORTS",panel.table.getValueAt(0,panel.table.convertColumnIndexToView(3)));
            toggle(panel);
            panel.table.setValueAt("Blue",2,panel.table.convertColumnIndexToView(2));
            assertEquals("Black, Blue",panel.table.getValueAt(0,panel.table.convertColumnIndexToView(2)));
            panel.table.setValueAt("OTHER",2,panel.table.convertColumnIndexToView(3));
            assertEquals("SPORTS, OTHER",panel.table.getValueAt(0,panel.table.convertColumnIndexToView(3)));
            toggle(panel);
            assertEquals("Black, Blue",panel.table.getValueAt(0,panel.table.convertColumnIndexToView(2)));
            assertEquals("SPORTS, OTHER",panel.table.getValueAt(0,panel.table.convertColumnIndexToView(3)));
        });
    }
    @Test void archiveIsSeparateFromInactiveAndHiddenUntilRequested()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            String source="""
                {"items":[
                  {"itemId":1,"name":"Inactive","active":false,"archived":false,"variants":[]},
                  {"itemId":2,"name":"Archived","active":true,"archived":true,"variants":[]}
                ],"materials":[],"presets":[],"placements":[]}
                """;
            var panel=new CustomItemInventoryPanel(null,()->{},(action,row)->{},id->{});
            panel.setState(LanJson.create().fromJson(source,State.class));
            assertEquals(1,panel.table.getRowCount());
            assertEquals("Inactive",panel.table.getValueAt(0,0));
            panel.archivedOnly.doClick();
            assertEquals(1,panel.table.getRowCount());
            assertEquals("Archived",panel.table.getValueAt(0,0));
            assertEquals(true,panel.table.getValueAt(0,panel.table.convertColumnIndexToView(8)));
            assertFalse(panel.table.isCellEditable(0,0));
            panel.archivedOnly.doClick();
            assertEquals("Inactive",panel.table.getValueAt(0,0));
        });
    }
    @Test void enterCommitsCellBeforeSavingAndAlsoSavesWhenTableHasFocus()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            var table=new JTable(new javax.swing.table.DefaultTableModel(new Object[][]{{"Original"}},new String[]{"Name"}));
            var saves=new java.util.concurrent.atomic.AtomicInteger();
            CustomItemInventoryPanel.installEnterSave(table,()->{
                assertFalse(table.isEditing());
                assertEquals("Updated",table.getValueAt(0,0));
                saves.incrementAndGet();
            });
            assertTrue(table.editCellAt(0,0));
            var field=(JTextField)table.getEditorComponent();field.setText("Updated");
            var enter=KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ENTER,0);
            var key=field.getInputMap(JComponent.WHEN_FOCUSED).get(enter);
            field.getActionMap().get(key).actionPerformed(new java.awt.event.ActionEvent(field,0,"enter"));
            assertEquals(1,saves.get());
            key=table.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(enter);
            table.getActionMap().get(key).actionPerformed(new java.awt.event.ActionEvent(table,0,"enter"));
            assertEquals(2,saves.get());
        });
    }
    @Test void dateDisplayAndChronologicalSortingKeepVariantsWithTheirParent()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            String source="""
                {"items":[
                  {"itemId":1,"name":"Older","createdAt":"2026-10-01T15:00:00Z","active":true,"hasVariants":true,"variants":[{"variantId":5,"itemId":1,"name":"Child","active":true,"createdAt":"2026-10-10T15:00:00Z"}]},
                  {"itemId":2,"name":"Newer","createdAt":"2026-10-09T15:00:00Z","active":true,"variants":[]},
                  {"itemId":3,"name":"Unknown","active":true,"variants":[]}
                ],"materials":[],"presets":[],"placements":[]}
                """;
            var panel=new CustomItemInventoryPanel(null,()->{},(action,row)->{},id->{});
            panel.setState(LanJson.create().fromJson(source,State.class));
            assertEquals(0,panel.table.getColumnModel().getColumn(panel.table.convertColumnIndexToView(11)).getMaxWidth());
            panel.showCreated.doClick();
            assertTrue(panel.table.getColumnModel().getColumn(panel.table.convertColumnIndexToView(11)).getMaxWidth()>0);
            assertTrue(panel.table.getValueAt(0,panel.table.convertColumnIndexToView(11)).toString().contains("1 Oct 2026"));
            assertFalse(panel.table.isCellEditable(0,panel.table.convertColumnIndexToView(11)));
            toggle(panel);
            panel.dateSort.setSelectedIndex(1);
            assertEquals("Newer",panel.table.getValueAt(0,0));
            assertTrue(panel.table.getValueAt(1,0).toString().contains("Older"));
            assertEquals("Child",panel.table.getValueAt(2,0).toString().trim());
            assertEquals("Unknown",panel.table.getValueAt(3,0));
            panel.dateSort.setSelectedIndex(2);
            assertTrue(panel.table.getValueAt(0,0).toString().contains("Older"));
            assertEquals("Child",panel.table.getValueAt(1,0).toString().trim());
            assertEquals("Newer",panel.table.getValueAt(2,0));
            clickHeader(panel,11);
            assertEquals(1,panel.dateSort.getSelectedIndex());
            assertEquals("Newer",panel.table.getValueAt(0,0));
            assertEquals("Unknown",panel.table.getValueAt(3,0));
        });
    }
    @Test void clickingHeadersSortsItemGroupsAndKeepsEditsOnTheCorrectRow()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            var state=LanJson.create().fromJson("""
                {"items":[
                  {"itemId":1,"name":"Zebra","quantity":10,"active":true,"hasVariants":true,"variants":[
                    {"variantId":5,"itemId":1,"name":"Small","quantity":10,"active":true}]},
                  {"itemId":2,"name":"Alpha","quantity":2,"active":true,"variants":[]}
                ],"materials":[],"presets":[],"placements":[]}
                """,State.class);
            var panel=new CustomItemInventoryPanel(null,()->{},(action,row)->{},id->{});
            panel.setState(state);
            toggle(panel);
            panel.table.setRowSelectionInterval(1,1);

            clickHeader(panel,0);
            assertEquals("Alpha",panel.table.getValueAt(0,0));
            assertEquals("Small",panel.table.getValueAt(2,0).toString().trim());
            assertEquals(2,panel.table.getSelectedRow());
            clickHeader(panel,0);
            assertEquals("Alpha",panel.table.getValueAt(2,0));

            int quantityColumn=panel.table.convertColumnIndexToView(6);
            panel.table.moveColumn(quantityColumn,1);
            clickHeader(panel,6);
            assertEquals("Alpha",panel.table.getValueAt(0,0));
            panel.table.setValueAt("12",2,1);
            assertEquals("12",panel.staged("V:5").get("quantity").getAsString());
            assertNull(panel.staged("I:2"));
            clickHeader(panel,6);
            assertEquals("Small",panel.table.getValueAt(1,0).toString().trim());
            assertEquals("12",panel.table.getValueAt(1,1));
            assertEquals("Alpha",panel.table.getValueAt(2,0));
        });
    }
    @Test void variantsExpandAndEditsSurviveCollapseWithoutOverwritingOtherFields()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            String source="{\"items\":[{\"itemId\":1,\"name\":\"Shirt\",\"hasVariants\":true,\"quantity\":10,\"active\":true,\"productType\":\"INVENTORY\",\"pricingType\":\"FIXED\",\"imageUrl\":\"parent-photo\",\"variants\":[{\"variantId\":5,\"itemId\":1,\"name\":\"Large blue\",\"size\":\"L\",\"color\":\"Blue\",\"fixedPrice\":1500,\"quantity\":10,\"reorderLevel\":2,\"active\":true,\"imageUrl\":\"\",\"extraBarcodes\":[\"keep-barcode\"]}]}],\"materials\":[],\"presets\":[],\"placements\":[]}";
            var panel=new CustomItemInventoryPanel(null,()->{},(action,row)->{},id->{});
            panel.setState(LanJson.create().fromJson(source,State.class));
            assertEquals(1,panel.table.getRowCount());assertFalse(panel.table.isCellEditable(0,0));
            int posColumn=panel.table.convertColumnIndexToView(12);
            assertTrue(panel.table.isCellEditable(0,posColumn));
            panel.table.setValueAt(true,0,posColumn);
            assertTrue(panel.staged("I:1").get("sellInPos").getAsBoolean());
            toggle(panel);assertEquals(2,panel.table.getRowCount());assertTrue(panel.table.isCellEditable(1,panel.table.convertColumnIndexToView(5)));
            assertEquals(true,panel.table.getValueAt(1,posColumn));
            assertFalse(panel.table.isCellEditable(1,posColumn));
            panel.table.setValueAt("1750",1,panel.table.convertColumnIndexToView(5));
            toggle(panel);assertEquals(1,panel.table.getRowCount());toggle(panel);
            assertEquals("1750",panel.table.getValueAt(1,panel.table.convertColumnIndexToView(5)));
            var staged=panel.staged("V:5");assertEquals(5,staged.get("variantId").getAsLong());
            assertEquals("keep-barcode",staged.getAsJsonArray("extraBarcodes").get(0).getAsString());
            assertEquals("",staged.get("imageUrl").getAsString());
            assertEquals("Blue",staged.get("color").getAsString());
        });
    }
    @Test void itemTypeBelongsToParentAndIsInheritedByAllVariantRows()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            var state=LanJson.create().fromJson("""
                {"items":[{"itemId":1,"name":"Plaque","itemType":"Awards","active":true,"hasVariants":true,"variants":[
                {"variantId":11,"itemId":1,"name":"Diamond","active":true},
                {"variantId":12,"itemId":1,"name":"Star","active":true}]}],"materials":[],"presets":[],"placements":[]}
                """,State.class);
            var panel=new CustomItemInventoryPanel(null,()->{},(a,b)->{},id->{});panel.setState(state);
            int column=panel.table.convertColumnIndexToView(24);
            assertEquals("Item Type",panel.table.getColumnName(column));
            assertTrue(panel.table.isCellEditable(0,column));assertEquals("Awards",panel.table.getValueAt(0,column));
            toggle(panel);assertEquals(3,panel.table.getRowCount());
            assertFalse(panel.table.isCellEditable(1,column));assertFalse(panel.table.isCellEditable(2,column));
            panel.table.setValueAt("Recognition",0,column);
            assertEquals("Recognition",panel.staged("I:1").get("itemType").getAsString());
            assertEquals("Recognition",panel.table.getValueAt(1,column));assertEquals("Recognition",panel.table.getValueAt(2,column));
            assertNull(panel.staged("V:11"));assertNull(panel.staged("V:12"));
            panel.table.setValueAt("Variant override",1,column);
            assertEquals("Recognition",panel.table.getValueAt(1,column));assertNull(panel.staged("V:11"));
            toggle(panel);toggle(panel);assertEquals("Recognition",panel.table.getValueAt(2,column));
            panel.search.setText("recognition");assertEquals(3,panel.table.getRowCount());
        });
    }
    private static void toggle(CustomItemInventoryPanel panel){
        var cell=panel.table.getCellRect(0,0,true);
        var event=new MouseEvent(panel.table,MouseEvent.MOUSE_CLICKED,System.currentTimeMillis(),0,cell.x+4,cell.y+4,1,false,MouseEvent.BUTTON1);
        for(var listener:panel.table.getMouseListeners())listener.mouseClicked(event);
    }
    private static void clickHeader(CustomItemInventoryPanel panel,int modelColumn){
        var header=panel.table.getTableHeader();
        header.setSize(header.getPreferredSize());
        var cell=header.getHeaderRect(panel.table.convertColumnIndexToView(modelColumn));
        header.dispatchEvent(new MouseEvent(header,MouseEvent.MOUSE_CLICKED,System.currentTimeMillis(),0,
                cell.x+cell.width/2,cell.y+cell.height/2,1,false,MouseEvent.BUTTON1));
    }
}

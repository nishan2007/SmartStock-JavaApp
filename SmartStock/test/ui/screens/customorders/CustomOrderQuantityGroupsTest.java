package ui.screens.customorders;

import com.google.gson.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CustomOrderQuantityGroupsTest {
    @Test void removedPiecesStayInHistoryButLeaveTheActiveOrder() {
        var data = CustomOrderDetailsPanelTest.fixture("0",false);
        var lines = data.getAsJsonArray("lines");
        var removed = lines.get(0).getAsJsonObject().deepCopy();
        removed.addProperty("custom_order_line_id",2);
        removed.addProperty("return_status","FULL");
        lines.add(removed);
        assertEquals(2,CustomOrderQuantityGroups.group(data).size());
        var active = CustomOrderQuantityGroups.activeGroups(data);
        assertEquals(1,active.size());
        assertEquals(java.util.List.of(lines.get(0)),active.get(0));
    }

    @Test void amendmentChoicesIncludeCustomerItemsMissingFromTheDetailSnapshot() {
        var details = CustomOrderDetailsPanelTest.fixture("0",false);
        var draft = JsonParser.parseString("""
                {"lines":[
                    {"id":1,"editable":false,"editBlock":"Printed","request":{"itemName":"Existing item"}},
                    {"id":2,"editable":true,"request":{"itemName":"Customer Item — Diary","printAddons":[{"materialName":"Logo"}]}}
                ]}
                """).getAsJsonObject();
        var choices = CustomOrdersLookupTabPanel.editChoices(details,draft);
        assertEquals(2,choices.size());
        assertEquals("Existing item — Locked (Printed)",choices.get(0).label());
        assertFalse(choices.get(0).selectable());
        assertEquals("Customer Item — Diary",choices.get(1).label());
        assertEquals(java.util.List.of(2L),choices.get(1).ids());
        assertTrue(choices.get(1).selectable());

        var anotherDiary = draft.getAsJsonArray("lines").get(1).getAsJsonObject().deepCopy();
        anotherDiary.addProperty("id",3);
        draft.getAsJsonArray("lines").add(anotherDiary);
        var group = CustomOrdersLookupTabPanel.editChoices(details,draft).get(1);
        assertEquals("Customer Item — Diary — Edit all 2",group.label());
        assertEquals(java.util.List.of(2L,3L),group.ids());
    }

    @Test void identicalItemsGroupWithoutLosingTheirLineIds(){
        var data=CustomOrderDetailsPanelTest.fixture("0",false);
        var lines=data.getAsJsonArray("lines");var original=lines.get(0).getAsJsonObject();
        for(int i=2;i<=16;i++){var next=original.deepCopy();next.addProperty("custom_order_line_id",i);lines.add(next);}
        var groups=CustomOrderQuantityGroups.group(data);
        assertEquals(1,groups.size());assertEquals(16,groups.get(0).size());
        assertEquals(16,groups.get(0).get(15).get("custom_order_line_id").getAsInt());
        lines.get(1).getAsJsonObject().addProperty("item_color","Blue");
        assertEquals(2,CustomOrderQuantityGroups.group(data).size());
    }
    @Test void differentDesignsAddonsOrProgressRemainSeparate(){
        var data=CustomOrderDetailsPanelTest.fixture("0",false);var original=data.getAsJsonArray("lines").get(0).getAsJsonObject();
        var next=original.deepCopy();next.addProperty("custom_order_line_id",2);data.getAsJsonArray("lines").add(next);
        next.addProperty("order_instructions","Different logo");assertEquals(2,CustomOrderQuantityGroups.group(data).size());
        next.addProperty("order_instructions",original.get("order_instructions").getAsString());
        data.getAsJsonArray("addons").add(JsonParser.parseString("{\"custom_order_line_id\":2,\"print_description\":\"Chest logo\"}"));
        assertEquals(2,CustomOrderQuantityGroups.group(data).size());
        data.getAsJsonArray("addons").remove(0);next.addProperty("production_status","READY");
        assertEquals(2,CustomOrderQuantityGroups.group(data).size());
    }
}

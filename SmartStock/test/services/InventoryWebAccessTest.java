package services;

import org.junit.jupiter.api.Test;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class InventoryWebAccessTest {
    @Test void inventoryPermissionGrantsOnlyInventoryAndSharedAuthentication() {
        var inventory=Set.of("VIEW_INVENTORY");
        assertTrue(EmployeeWebServer.canAuthenticate(inventory));
        for(String route:Set.of("auth/session","auth/logout","inventory/search"))
            assertDoesNotThrow(()->EmployeeWebServer.requireRouteAccess(route,inventory));
        for(String route:Set.of("employees","history","overseas","orders/dashboard","orders/assign","balance-sheet"))
            assertThrows(SecurityException.class,()->EmployeeWebServer.requireRouteAccess(route,inventory));
    }
    @Test void thumbnailPreservesProductShape()throws Exception {
        var source=new java.awt.image.BufferedImage(800,400,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var bytes=new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(source,"jpeg",bytes);
        String url=InventoryWebService.thumbnail(bytes.toByteArray());
        var image=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(java.util.Base64.getDecoder().decode(url.split(",")[1])));
        assertEquals(160,image.getWidth());
        assertEquals(80,image.getHeight());
    }
    @Test void otherWebPermissionsDoNotGrantInventory() {
        for(String key:Set.of("ACCESS_EMPLOYEE_WEB","BALANCE_SHEET","EDIT_ITEM","RECEIVING_INVENTORY"))
            assertThrows(SecurityException.class,()->EmployeeWebServer.requireRouteAccess("inventory/search",Set.of(key)));
    }
}

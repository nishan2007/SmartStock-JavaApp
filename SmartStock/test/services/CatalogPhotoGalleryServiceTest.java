package services;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CatalogPhotoGalleryServiceTest {
    @Test void ordersOnlyApprovedSlotsAcrossDifferentArrivalSequences() {
        var coverage=java.util.Map.of("ad_square","sq","ad_portrait","pt","ad_story","st","ad_landscape","ls");
        var expected=List.of("front","sq","side","pt","st","ls","back");
        for (var sequence:List.of(List.of("front","ls","side","pt","sq","st","back"),
                List.of("front","st","side","ls","pt","sq","back"),expected))
            assertEquals(expected,ProductMediaSync.ordered(sequence,coverage));
        assertEquals(List.of("pt","detail","ls"),ProductMediaSync.ordered(List.of("ls","detail","pt"),coverage));
    }

    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="SMARTSTOCK_TEST_CUSTOM_PG_PORT",matches="[0-9]+")
    void reordersOnlyTheSelectedOwnerAndIsIdempotent() throws Exception {
        String url="jdbc:postgresql://127.0.0.1:"+System.getenv("SMARTSTOCK_TEST_CUSTOM_PG_PORT")+"/custom_sync_test";
        try(var c=java.sql.DriverManager.getConnection(url,"testonly",System.getenv("PGPASSWORD"));var s=c.createStatement()){
            c.setAutoCommit(false);
            s.execute("CREATE TEMP TABLE products(product_id integer,additional_image_urls jsonb)");
            s.execute("CREATE TEMP TABLE product_image_coverage(product_id integer,image_kind text,image_reference text)");
            s.execute("INSERT INTO products SELECT id,jsonb_build_array('wide','side','square') FROM generate_series(1,2) id");
            s.execute("INSERT INTO product_image_coverage VALUES (1,'ad_landscape','wide'),(1,'ad_square','square'),(2,'ad_story','side')");
            assertTrue(ProductMediaSync.reorder(c,1));
            assertFalse(ProductMediaSync.reorder(c,1));
            assertEquals(List.of("square","side","wide"),CatalogPhotoGalleryService.load(c,"products","product_id",1));
            assertEquals(List.of("wide","side","square"),CatalogPhotoGalleryService.load(c,"products","product_id",2));
            c.rollback();
        }
    }

    @Test void preservesPhotoOrderWithoutRepeatingThePrimary() throws Exception {
        assertEquals(List.of("second", "third"), CatalogPhotoGalleryService.normalize("first",
                List.of(" second ", "first", "third", "second")));
    }

    @Test void rejectsTooManyPhotos() {
        List<String> photos = new ArrayList<>();
        for (int i = 0; i < 21; i++) photos.add("photo-" + i);
        assertThrows(SQLException.class, () -> CatalogPhotoGalleryService.normalize("primary", photos));
    }

    @Test void promotionKeepsTheOldPrimaryAndExistingGalleryInOrder() throws Exception {
        assertEquals(List.of("side-one", "side-two", "old-primary"),
                CatalogPhotoGalleryService.afterPromotion("old-primary", "new-primary",
                        List.of("side-one", "new-primary", "side-two")));
    }
}

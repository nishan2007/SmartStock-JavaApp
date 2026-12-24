package services;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StorefrontEditorialPageTest {
    @Test void discoveryPagesHaveDistinctIndexableMetadata(){
        String template="<html><head><title>Store</title><meta name=\"description\" content=\"generic\"></head><body><div id=\"root\"></div></body></html>";
        assertEquals(3,StorefrontEditorialPage.paths().size());
        for(String path:StorefrontEditorialPage.paths()){
            String html=StorefrontEditorialPage.render(template,"https://deckers.example",path);
            assertTrue(html.contains("rel=\"canonical\" href=\"https://deckers.example/shop/"+path+"\""));
            assertTrue(html.contains("og:description"));
            assertTrue(html.contains("<h1>"));
            for (String department : new String[]{"stationery","arts-crafts","school","office"}) {
                assertTrue(html.contains("href=\"/shop/#shop/department/"+department+"\""));
            }
            for (String slug : new String[]{"custom-t-shirts","embroidery","laser-engraving","sublimation","3d-printing","business-printing","large-format-printing","business-cards"}) {
                assertTrue(StorefrontServicePage.has(slug));
                assertTrue(html.contains("href=\"/shop/services/"+slug+"\""));
            }
            assertTrue(html.contains("Arts &amp; Crafts"));
            assertTrue(html.contains("href=\"/shop/business\">Business &amp; Branding</a>"));
            if("business".equals(path)){
                assertTrue(html.contains("<title>Business &amp; Branding | Deckers</title>"));
                assertTrue(html.contains("<h1>Business &amp; Branding</h1>"));
                assertTrue(html.contains("billbooks"));
                assertTrue(html.contains("branded customer gifts"));
            }
            assertFalse(html.contains("content=\"generic\""));
        }
        assertThrows(IllegalArgumentException.class,()->StorefrontEditorialPage.render(template,"https://deckers.example","unknown"));
    }
}

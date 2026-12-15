package services;

import java.net.URI;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OverseasProductPreviewTest {
    @Test void usesTheLinkedVariantAndShowsOtherPublishedOptions() {
        var page = Jsoup.parse("""
                <script type="application/ld+json">
                {"@graph":[{"@type":"ProductGroup","name":"Trail shoes","description":"Rubber &amp; mesh",
                  "image":{"contentUrl":"https://m.media-amazon.com/images/group.jpg"},
                  "hasVariant":[{"@type":"Product","url":"/dp/B000000001?variant=red","color":"Red","size":"8"},
                    {"@type":["Product"],"url":"/dp/B000000001?variant=blue","size":{"name":"9"},
                      "additionalProperty":{"@type":"PropertyValue","name":"Colour","value":"Blue"}}]}]}
                </script>
                """);
        var selected = OverseasProductPreview.parse(page, URI.create("https://www.amazon.com/dp/B000000001?variant=blue"));
        assertEquals("Trail shoes — Rubber & mesh", selected.description());
        assertEquals("Size 9 · Colour Blue", selected.options());
        assertEquals("Sizes 8, 9 · Colours Red, Blue", selected.availableOptions());
        assertEquals("https://m.media-amazon.com/images/group.jpg", selected.image());

        var unspecified = OverseasProductPreview.parse(page, URI.create("https://www.amazon.com/dp/B000000001"));
        assertEquals("", unspecified.options());
        assertEquals(selected.availableOptions(), unspecified.availableOptions());
    }

    @Test void fallsBackToSocialMetadataOnProductPagesOnly() {
        var page = Jsoup.parse("""
                <script type="application/ld+json">broken</script>
                <meta content="Shoes &amp; socks" property="og:title">
                <meta property="og:description" content="Two pairs">
                <meta name="twitter:image" content="/product.jpg">
                """);
        var product = OverseasProductPreview.parse(page, URI.create("https://www.ebay.com/itm/123"));
        assertEquals("Shoes & socks — Two pairs", product.description());
        assertEquals("/product.jpg", product.image());
        assertEquals("", OverseasProductPreview.parse(page, URI.create("https://www.ebay.com/")).description());
    }

    @Test void limitsEveryFetchToApprovedHttpsRetailersAndImageHosts() {
        assertTrue(OverseasProductPreview.allowed(URI.create("https://a.co/d/test"), false));
        var image = URI.create("https://m.media-amazon.com/test.jpg");
        assertTrue(OverseasProductPreview.allowed(image, true));
        assertFalse(OverseasProductPreview.allowed(image, false));
        for (String url : new String[]{"http://www.amazon.com", "https://www.amazon.com:8443",
                "https://www.amazon.com@another.example/", "https://www.amazon.com.another.example/",
                "https://localhost/", "file:///example.jpg"}) {
            assertFalse(OverseasProductPreview.allowed(URI.create(url), true), url);
        }
    }

    @Test void acceptsSheinMobileAndShareUrlsAndRecognizesVerificationPages() {
        var product = URI.create("https://m.shein.com/us/goods-p-38740813.html");
        assertTrue(OverseasProductPreview.allowed(product, false));
        assertTrue(OverseasProductPreview.allowed(URI.create("https://onelink.shein.com/9/example"), false));
        assertFalse(OverseasProductPreview.isSheinVerification(product));
        assertTrue(OverseasProductPreview.isSheinVerification(URI.create("https://us.shein.com/risk/challenge")));
        assertTrue(OverseasProductPreview.isSheinVerification(URI.create("https://m.shein.com/us/risk/challenge")));
        assertFalse(OverseasProductPreview.isSheinVerification(URI.create("https://www.walmart.com/risk/challenge")));
    }
}

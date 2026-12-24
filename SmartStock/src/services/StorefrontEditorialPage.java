package services;

import java.util.Map;
import java.util.Set;

/** Public discovery pages that can be crawled without running JavaScript. */
final class StorefrontEditorialPage {
    private record Page(String title,String description,String heading,String summary) { }
    private static final Map<String,Page> PAGES=Map.of(
        "services",new Page("Custom services | Deckers",
            "Explore T-shirt printing, embroidery, laser engraving, sublimation, 3D printing, business printing and signs at Deckers in Guyana.",
            "Custom services","Choose an item or a technique. We can help you work out sizes, artwork and pricing."),
        "business",new Page("Business &amp; Branding | Deckers",
            "Explore billbooks, business cards, large format printing, staff uniforms and branded customer gifts at Deckers in Guyana.",
            "Business &amp; Branding","Print billbooks and banners, outfit your team and thank customers with branded gifts."),
        "about",new Page("About Deckers",
            "Discover stationery, arts and crafts, school and office supplies and custom printing at Deckers in Guyana.",
            "About Deckers","Our roots are in the stationery, art materials and everyday supplies that fill classrooms and offices across Guyana. We also print class T-shirts, embroider uniforms and personalise gifts.")
    );
    private static final String DISCOVERY_LINKS="""
        <nav aria-label="Shop supplies">
          <a href="/shop/#shop/department/stationery">Stationery</a> ·
          <a href="/shop/#shop/department/arts-crafts">Arts &amp; Crafts</a> ·
          <a href="/shop/#shop/department/school">School Supplies</a> ·
          <a href="/shop/#shop/department/office">Office Supplies</a> ·
          <a href="/shop/business">Business &amp; Branding</a>
        </nav>
        <nav aria-label="Custom services">
          <a href="/shop/services/custom-t-shirts">T-Shirt Printing</a> ·
          <a href="/shop/services/embroidery">Embroidery</a> ·
          <a href="/shop/services/laser-engraving">Laser Engraving</a> ·
          <a href="/shop/services/sublimation">Sublimation</a> ·
          <a href="/shop/services/3d-printing">3D Printing</a> ·
          <a href="/shop/services/large-format-printing">Large Format Printing</a> ·
          <a href="/shop/services/business-cards">Business Cards</a> ·
          <a href="/shop/services/business-printing">Business Printing</a>
        </nav>
        <a href="/shop/">Shop Deckers</a>
        """;
    private StorefrontEditorialPage() { }
    static Set<String> paths(){return PAGES.keySet();}
    static boolean has(String path){return PAGES.containsKey(path);}
    static String render(String template,String origin,String path){
        Page page=PAGES.get(path);
        if(page==null)throw new IllegalArgumentException("Unknown discovery page.");
        String url=origin+"/shop/"+path;
        String head="<title>"+page.title()+"</title>"+
            "<meta name=\"description\" content=\""+page.description()+"\"/>"+
            "<link rel=\"canonical\" href=\""+url+"\"/>"+
            "<meta property=\"og:type\" content=\"website\"/>"+
            "<meta property=\"og:title\" content=\""+page.title()+"\"/>"+
            "<meta property=\"og:description\" content=\""+page.description()+"\"/>"+
            "<meta property=\"og:url\" content=\""+url+"\"/>";
        String fallback="<main><h1>"+page.heading()+"</h1><p>"+page.summary()+"</p>"+DISCOVERY_LINKS+"</main>";
        return template.replaceFirst("<title>[^<]*</title>","")
            .replaceFirst("<meta name=\"description\"[^>]*>","")
            .replace("</head>",head+"</head>")
            .replace("<div id=\"root\"></div>","<div id=\"root\">"+fallback+"</div>");
    }
}

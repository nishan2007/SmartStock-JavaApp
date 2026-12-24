package services;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsExchange;
import data.DatabaseConfig;
import data.DatabaseMode;
import data.EnvironmentProfile;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.time.Instant;
import java.util.*;

/** A separate, default-off machine principal. No employee login, SQL or arbitrary media requests. */
final class SocialMediaAccess {
    static final String PATH="/v1/social/read";
    private static final Set<String> COLUMNS=Set.of("kind","id","name","sku","description","size","color",
            "price","quantity","product_type","pricing_type","area_price_unit","category","brand","photoCount");
    record Grant(int location, Properties policy) {}
    private SocialMediaAccess() {}

    static Grant authorize(HttpExchange x, DatabaseConfig config) {
        if (!(x instanceof HttpsExchange) || !PATH.equals(x.getRequestURI().getRawPath())
                || x.getRequestURI().getRawQuery()!=null || config.mode()!=DatabaseMode.SERVER
                || config.locationId()==null || ServerRoleGuard.state()!=ServerRoleGuard.State.PRIMARY
                || Boolean.getBoolean("smartstock.remote.gateway") || x.getRequestHeaders().containsKey("Origin"))
            return null;
        var file=EnvironmentProfile.active().file("social-reader.properties");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        try (var input=Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            var policy=new Properties();
            policy.load(input);
            return verify(policy,config.locationId(),x.getRequestHeaders().getFirst("X-SmartStock-Device"));
        } catch (Exception denied) { return null; }
    }

    static Grant verify(Properties policy,int location,String credential) {
        if (!"true".equals(policy.getProperty("enabled")) || location<=0
                || !String.valueOf(location).equals(policy.getProperty("location"))
                || credential==null || !credential.matches("social_[a-f0-9]{64}")) return null;
        String expected=policy.getProperty("sha256","");
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                LanSecurity.sha256(credential).getBytes(StandardCharsets.US_ASCII))) return null;
        return new Grant(location,policy);
    }

    static Map<String,Object> project(Map<?,?> row) {
        Map<String,Object> safe=new LinkedHashMap<>();
        for(String key:COLUMNS) if(row.get(key)!=null) safe.put(key,row.get(key));
        if(!"INVENTORY".equals(row.get("product_type"))) safe.remove("quantity");
        if(!"FIXED".equals(row.get("pricing_type"))) safe.remove("price");
        return safe;
    }

    static String validate(JsonObject b) {
        String op=string(b,"operation");
        Set<String> allowed=switch(op) {
            case "search" -> Set.of("operation","query","offset","stock","kind");
            case "photo" -> Set.of("operation","kind","photoId","photoIndex");
            case "employee" -> Set.of("operation","alias","platform");
            default -> throw new IllegalArgumentException();
        };
        if(!allowed.containsAll(b.keySet())) throw new IllegalArgumentException();
        for(String key:b.keySet()) {
            if(Set.of("offset","photoId","photoIndex").contains(key)) {
                var v=b.get(key);
                if(!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()
                        || !v.getAsString().matches("[0-9]{1,10}") || v.getAsLong()>Integer.MAX_VALUE)
                    throw new IllegalArgumentException();
            } else if(string(b,key).length()>150) throw new IllegalArgumentException();
        }
        if(op.equals("photo") && (!b.has("photoId") || !b.has("photoIndex") || !b.has("kind")))
            throw new IllegalArgumentException();
        if(op.equals("employee") && !string(b,"alias").matches("[a-z]{1,24}")) throw new IllegalArgumentException();
        if(op.equals("employee") && b.has("platform") && !EmployeeSocialProfiles.supported(string(b,"platform")))
            throw new IllegalArgumentException();
        return op;
    }

    private static String string(JsonObject b,String key) {
        var v=b.get(key);
        if(v==null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
        return v.getAsString();
    }

    static Map<String,Object> read(Connection c,Grant grant,JsonObject b) throws Exception {
        var out=new LinkedHashMap<String,Object>();
        out.put("locationId",grant.location());
        out.put("checkedAt",Instant.now().toString());
        switch(validate(b)) {
            case "employee" -> {
                String id=grant.policy().getProperty("employee."+string(b,"alias"),"");
                out.put("status","unknown");
                if(id.matches("[1-9][0-9]{0,8}")) {
                    try(var ps=c.prepareStatement("""
                            SELECT u.is_active AND u.hire_date<=CURRENT_DATE, u.social_profiles
                            FROM users u JOIN user_locations l ON u.user_id=l.user_id
                            WHERE u.user_id=? AND l.location_id=?
                            """)) {
                        ps.setInt(1,Integer.parseInt(id));
                        ps.setInt(2,grant.location());
                        try(var r=ps.executeQuery()){
                            if(r.next()) {
                                boolean active=r.getBoolean(1);
                                out.put("status",active?"active":"inactive");
                                if(active && b.has("platform")) {
                                    String platform=string(b,"platform");
                                    EmployeeSocialProfiles.read(r.getString(2)).stream()
                                            .filter(p->p.readyForTag() && platform.equals(p.platform()))
                                            .findFirst().ifPresent(p->out.put("approvedProfile",p));
                                }
                            }
                        }
                    }
                }
            }
            case "photo" -> out.put("photo",InventoryWebService.catalogue(c,grant.location(),b,false).get("photo"));
            case "search" -> {
                var data=InventoryWebService.catalogue(c,grant.location(),b,false);
                List<Map<String,Object>> items=new ArrayList<>();
                for(Object o:(List<?>)data.get("items")) items.add(project((Map<?,?>)o));
                out.put("items",items);
                out.put("hasMore",data.get("hasMore"));
                out.put("nextOffset",data.get("nextOffset"));
            }
        }
        return out;
    }
}

package services;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;

public final class EmployeeSocialProfiles {
    private EmployeeSocialProfiles() {}
    private static final Gson JSON = new Gson();
    private static final Map<String,String> HOSTS = Map.of(
            "Instagram","instagram.com", "Facebook","facebook.com",
            "TikTok","tiktok.com", "LinkedIn","linkedin.com");

    public record Profile(String platform, String handle, String url, boolean allowTag) {
        // A share code is opaque. Only a direct profile can identify a tagging target.
        public boolean readyForTag() { return allowTag && !handle.isEmpty(); }
    }

    static boolean supported(String platform) { return HOSTS.containsKey(platform); }

    static Profile parse(String platform, String input, boolean allowTag) {
        String host = HOSTS.get(platform);
        if (host == null || input.length() > 512) throw new IllegalArgumentException();
        String value = input.strip().replaceAll("^[\\p{Cf}\\p{Z}\\s]+|[\\p{Cf}\\p{Z}\\s]+$", "");
        String prefix = switch (platform) {
            case "LinkedIn" -> "in/";
            case "TikTok" -> "@";
            default -> "";
        };
        if (value.contains("/")) {
            URI uri = URI.create(value.contains("://") ? value : "https://" + value);
            String domain = Objects.toString(uri.getHost(),"").toLowerCase(Locale.ROOT);
            boolean shortTikTok = platform.equals("TikTok") && Set.of("vm.tiktok.com","vt.tiktok.com").contains(domain);
            boolean mobile = !platform.equals("LinkedIn") && domain.equals("m."+host);
            if (!"https".equalsIgnoreCase(uri.getScheme()) ||
                    !(domain.equals(host) || domain.equals("www."+host) || mobile || shortTikTok)
                    || uri.getUserInfo()!=null || uri.getPort()!=-1) throw new IllegalArgumentException();
            String path = uri.getRawPath().replaceFirst("/$", "");
            if (shortTikTok) {
                if (!path.matches("/[A-Za-z0-9_-]{5,128}")) throw new IllegalArgumentException();
                return new Profile(platform,"","https://"+domain+path+"/",allowTag);
            }
            if ((platform.equals("TikTok") && path.matches("/t/[A-Za-z0-9_-]{5,128}"))
                    || ((platform.equals("Facebook") || platform.equals("Instagram"))
                        && path.matches("/share/[A-Za-z0-9_-]{5,128}"))) {
                return new Profile(platform,"","https://www."+host+path+"/",allowTag);
            }
            if (platform.equals("Facebook") && path.equals("/profile.php")) {
                String id = Objects.toString(uri.getRawQuery(),"").split("&")[0];
                if (!id.matches("id=[1-9][0-9]{0,19}")) throw new IllegalArgumentException();
                return new Profile(platform,id.substring(3),"https://www.facebook.com/profile.php?"+id,allowTag);
            }
            if (platform.equals("Instagram")) path = path.replaceFirst("^/_u/", "/")
                    .replaceFirst("^/(?:@|%40)", "/");
            if (platform.equals("TikTok")) path = path.replaceFirst("^/%40", "/@");
            if (!path.startsWith("/"+prefix)) throw new IllegalArgumentException();
            value = path.substring(1+prefix.length());
            if ((platform.equals("Instagram") || platform.equals("Facebook"))
                    && Set.of("share","reel","reels","stories","watch","p","explore","accounts","groups","login")
                        .contains(value.toLowerCase(Locale.ROOT))) throw new IllegalArgumentException();
        } else value = value.replaceFirst("^@", "");
        String pattern = switch(platform) {
            case "Instagram" -> "[A-Za-z0-9._]{1,30}";
            case "TikTok" -> "[A-Za-z0-9._]{1,24}";
            case "LinkedIn" -> "[A-Za-z0-9-]{1,100}";
            default -> "[A-Za-z0-9.]{1,80}";
        };
        if (!value.matches(pattern) || value.startsWith(".") || value.endsWith(".") || value.contains("..")
                || value.toLowerCase(Locale.ROOT).endsWith(".php")) throw new IllegalArgumentException();
        return new Profile(platform,value,"https://www."+host+"/"+prefix+value,allowTag);
    }

    static List<Profile> read(String stored) {
        if (stored==null || stored.isBlank()) return List.of();
        List<Profile> result = new ArrayList<>();
        for (var item : JsonParser.parseString(stored).getAsJsonArray()) {
            var p = JSON.fromJson(item,Profile.class);
            result.add(parse(p.platform(),p.url(),p.allowTag()));
        }
        return result;
    }

    static void save(Connection c, int userId, JsonObject body) throws SQLException {
        if (!body.keySet().equals(Set.of("platform","profile","allowTag"))
                || !body.get("platform").isJsonPrimitive() || !body.getAsJsonPrimitive("platform").isString()
                || !body.get("profile").isJsonPrimitive() || !body.getAsJsonPrimitive("profile").isString()
                || !body.get("allowTag").isJsonPrimitive() || !body.getAsJsonPrimitive("allowTag").isBoolean())
            throw new IllegalArgumentException();
        String platform = body.get("platform").getAsString();
        String input = body.get("profile").getAsString();
        if (!supported(platform)) throw new IllegalArgumentException();
        Profile next = input.isBlank() ? null : parse(platform,input,body.get("allowTag").getAsBoolean());
        List<Profile> profiles;
        try (var p=c.prepareStatement("SELECT social_profiles FROM users WHERE user_id=? AND is_active=TRUE FOR UPDATE")) {
            p.setInt(1,userId);
            try (var r=p.executeQuery()) {
                if (!r.next()) throw new SecurityException("Account unavailable.");
                profiles = new ArrayList<>(read(r.getString(1)));
            }
        }
        profiles.removeIf(p -> p.platform().equals(platform));
        if (next!=null) profiles.add(next);
        try (var p=c.prepareStatement("UPDATE users SET social_profiles=?, updated_at=CURRENT_TIMESTAMP WHERE user_id=? AND is_active=TRUE")) {
            p.setString(1,JSON.toJson(profiles));
            p.setInt(2,userId);
            if (p.executeUpdate()!=1) throw new SecurityException("Account unavailable.");
        }
    }
}

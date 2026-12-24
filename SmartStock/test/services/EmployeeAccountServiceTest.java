package services;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import java.sql.*;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class EmployeeAccountServiceTest {
    @Test void socialLinksUseCanonicalPlatformHosts() {
        assertEquals("https://www.tiktok.com/@example",EmployeeSocialProfiles.parse("TikTok","@example",true).url());
        assertEquals("example",EmployeeSocialProfiles.parse("LinkedIn","linkedin.com/in/example/",false).handle());
        assertEquals("123",EmployeeSocialProfiles.parse("Facebook","https://m.facebook.com/profile.php?id=123&ref=a",false).handle());
        for(String link:Set.of("https://instagram.com.evil.com/name","https://bad@instagram.com/name",
                "javascript:alert(1)","https://instagram.com/p/abc","../","@bad name"))
            assertThrows(IllegalArgumentException.class,()->EmployeeSocialProfiles.parse("Instagram",link,false));
    }

    @Test void shareCodesRoundTripWithoutBecomingTaggingHandles() {
        for(String[] input:new String[][]{
                {"Facebook","https://www.facebook.com/share/1HFK4RrS9/?mibextid=example"},
                {"Instagram","https://www.instagram.com/share/ABC_d-123/?igsh=example"},
                {"TikTok","https://vt.tiktok.com/ZSMabc12/?_t=test"},
                {"TikTok","https://vm.tiktok.com/ZSMabc12/"},
                {"TikTok","https://www.tiktok.com/t/ZSMabc12/"}}) {
            var link=EmployeeSocialProfiles.parse(input[0],input[1],true);
            assertEquals("",link.handle());
            assertTrue(link.allowTag());
            assertFalse(link.readyForTag());
            assertEquals(input[1].split("\\?")[0],link.url());
            var stored=new com.google.gson.Gson().toJson(java.util.List.of(link));
            assertEquals(link,EmployeeSocialProfiles.read(stored).get(0));
        }
    }

    @Test void mobileProfilesPreserveNamesAndConsent() {
        for(String[] input:new String[][]{
                {"Instagram","\u200ehttps://www.instagram.com/sample.user/?igsh=abc==\u200b"},
                {"Instagram","instagram.com/_u/sample.user/"},
                {"Instagram","https://m.instagram.com/@sample.user"},
                {"TikTok","https://m.tiktok.com/%40sample.user?_t=abc"},
                {"TikTok","https://www.tiktok.com/@sample.user?_r=1&_t=abc"}}) {
            var link=EmployeeSocialProfiles.parse(input[0],input[1],true);
            assertEquals("sample.user",link.handle());
            assertTrue(link.readyForTag());
            assertFalse(EmployeeSocialProfiles.parse(input[0],link.url(),false).readyForTag());
        }
    }

    @Test void rejectPostsAndUntrustedShortLinks() {
        for(String[] input:new String[][]{
                {"Facebook","https://facebook.com/share/p/abcdef/"},
                {"Facebook","https://facebook.com/share/v/abcdef/"},
                {"Facebook","https://facebook.com/share/abc%2Fdef"},
                {"Instagram","https://instagram.com/reel/ABC123/"},
                {"Instagram","https://instagram.com/share/reel/ABC123"},
                {"TikTok","https://www.tiktok.com/@sample/video/123"},
                {"TikTok","https://vm.tiktok.com.evil.org/ZSMabc12/"},
                {"TikTok","https://vt.tiktok.com:8080/ZSMabc12/"},
                {"TikTok","http://vt.tiktok.com/ZSMabc12/"},
                {"Instagram","https://vm.tiktok.com/ZSMabc12/"}})
            assertThrows(IllegalArgumentException.class,()->EmployeeSocialProfiles.parse(input[0],input[1],true));
    }

    @Test void nicknamesSupportRemovalAndRejectControlCharacters() {
        assertEquals("Jamie",EmployeeAccountService.nickname(" Jamie "));
        assertEquals("",EmployeeAccountService.nickname("   "));
        assertThrows(IllegalArgumentException.class,()->EmployeeAccountService.nickname("a\nb"));
        assertThrows(IllegalArgumentException.class,()->EmployeeAccountService.nickname("a".repeat(101)));
        assertEquals("a".repeat(100),EmployeeAccountService.nickname("a".repeat(100)));
    }

    @Test void passwordWhitespaceIsPartOfTheSecret()throws Exception {
        JsonObject body=new JsonObject();body.addProperty("currentPassword","  secret  ");
        assertEquals("  secret  ",EmployeeWebServer.accountPassword(body,"currentPassword"));
        assertThrows(EmployeeWebServer.WebError.class,()->EmployeeWebServer.accountPassword(body,"newPassword"));
        body.addProperty("newPassword",false);
        assertThrows(EmployeeWebServer.WebError.class,()->EmployeeWebServer.accountPassword(body,"newPassword"));
    }

    @Test void selfServiceDoesNotRequireUnrelatedAppPermissions() {
        for(String route:Set.of("account/profile","account/nickname","account/social","account/password")) {
            assertDoesNotThrow(()->EmployeeWebServer.requireRouteAccess(route,Set.of("ACCESS_SCHEDULER")));
            assertFalse(MobileDeviceService.routeApps("employee",route).isEmpty());
        }
        assertThrows(SecurityException.class,()->EmployeeWebServer.requireRouteAccess("employees",Set.of()));
    }

    @Test void profileWhitelistsFieldsAndNicknameUpdateCannotTargetAnotherEmployee()throws Exception {
        String url=System.getProperty("smartstock.account.test.jdbc","");assumeTrue(!url.isBlank());
        if(!Set.of("jdbc:postgresql://127.0.0.1:56561/postgres","jdbc:postgresql://127.0.0.1:56563/postgres").contains(url))throw new IllegalArgumentException("Use disposable account cluster.");
        try(Connection c=DriverManager.getConnection(url,"postgres","");Statement st=c.createStatement()) {
            st.execute("CREATE TEMP TABLE users(user_id int PRIMARY KEY,username text,full_name text,nickname text,email text,phone text,employee_photo_url text,is_active boolean,updated_at timestamptz,salary numeric)");
            st.execute("INSERT INTO users VALUES(1,'one','Employee One','First','one@example.com','123',NULL,TRUE,now(),99999),(2,'two','Employee Two','Second',NULL,NULL,NULL,TRUE,now(),12345)");
            st.execute("ALTER TABLE users ADD COLUMN employee_photo_frame text, ADD COLUMN employee_photo_source_url text, ADD COLUMN social_profiles text");
            st.execute("ALTER TABLE users ADD COLUMN hire_date date DEFAULT CURRENT_DATE");
            st.execute("CREATE TEMP TABLE user_locations(user_id int,location_id int)");
            st.execute("INSERT INTO user_locations VALUES (1,1)");
            var policy=new java.util.Properties();
            policy.setProperty("employee.sample","1");
            var grant=new SocialMediaAccess.Grant(1,policy);
            var lookup=new JsonObject();
            lookup.addProperty("operation","employee");
            lookup.addProperty("alias","sample");
            lookup.addProperty("platform","Instagram");
            var change=new JsonObject();
            change.addProperty("platform","Instagram");
            change.addProperty("profile","@first");
            change.addProperty("allowTag",false);
            EmployeeSocialProfiles.save(c,1,change);
            assertFalse(SocialMediaAccess.read(c,grant,lookup).containsKey("approvedProfile"));
            change.addProperty("profile","https://www.instagram.com/new.name/?utm_source=test");
            change.addProperty("allowTag",true);
            EmployeeSocialProfiles.save(c,1,change);
            assertEquals("new.name",((EmployeeSocialProfiles.Profile)SocialMediaAccess.read(c,grant,lookup).get("approvedProfile")).handle());
            assertFalse(SocialMediaAccess.read(c,new SocialMediaAccess.Grant(2,policy),lookup).containsKey("approvedProfile"));
            lookup.addProperty("platform","Facebook");
            assertFalse(SocialMediaAccess.read(c,grant,lookup).containsKey("approvedProfile"));
            var shared=change.deepCopy();
            shared.addProperty("platform","Facebook");
            shared.addProperty("profile","https://www.facebook.com/share/1HFK4RrS9/?mibextid=example");
            EmployeeSocialProfiles.save(c,1,shared);
            var profiles=(java.util.List<?>)EmployeeAccountService.profile(c,1).get("socialProfiles");
            assertTrue(profiles.contains(EmployeeSocialProfiles.parse("Facebook","facebook.com/share/1HFK4RrS9/",true)));
            assertFalse(SocialMediaAccess.read(c,grant,lookup).containsKey("approvedProfile"));
            shared.addProperty("profile","example.name");
            EmployeeSocialProfiles.save(c,1,shared);
            assertTrue(SocialMediaAccess.read(c,grant,lookup).containsKey("approvedProfile"));
            shared.addProperty("profile","");
            EmployeeSocialProfiles.save(c,1,shared);
            lookup.addProperty("platform","Instagram");
            assertEquals(java.util.List.of(),EmployeeAccountService.profile(c,2).get("socialProfiles"));
            change.addProperty("userId",2);
            assertThrows(IllegalArgumentException.class,()->EmployeeSocialProfiles.save(c,1,change));
            change.remove("userId");
            change.addProperty("allowTag",false);
            EmployeeSocialProfiles.save(c,1,change);
            assertFalse(SocialMediaAccess.read(c,grant,lookup).containsKey("approvedProfile"));
            change.addProperty("profile","");
            EmployeeSocialProfiles.save(c,1,change);
            assertEquals(java.util.List.of(),EmployeeAccountService.profile(c,1).get("socialProfiles"));
            var profile=EmployeeAccountService.profile(c,1);
            assertEquals(Set.of("name","nickname","email","phone","photo","socialProfiles"),profile.keySet());
            assertEquals("",profile.get("photo"));
            var photoFile=java.nio.file.Files.createTempFile("account-photo-",".png");
            try {
                var image=new java.awt.image.BufferedImage(640,480,java.awt.image.BufferedImage.TYPE_INT_RGB);
                javax.imageio.ImageIO.write(image,"png",photoFile.toFile());
                try(var p=c.prepareStatement("UPDATE users SET employee_photo_url=? WHERE user_id=1")){p.setString(1,photoFile.toString());p.executeUpdate();}
                String photo=EmployeeAccountService.profile(c,1).get("photo").toString();
                assertTrue(photo.startsWith("data:image/jpeg;base64,"));
                var thumbnail=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(java.util.Base64.getDecoder().decode(photo.substring(photo.indexOf(',')+1))));
                assertEquals(320,thumbnail.getWidth());assertEquals(320,thumbnail.getHeight());
            }finally{java.nio.file.Files.deleteIfExists(photoFile);}
            EmployeeAccountService.saveNickname(c,1,"New nickname");
            assertEquals("New nickname",EmployeeAccountService.profile(c,1).get("nickname"));
            assertEquals("Second",EmployeeAccountService.profile(c,2).get("nickname"));
            EmployeeAccountService.saveNickname(c,1,"");
            assertEquals("",EmployeeAccountService.profile(c,1).get("nickname"));
            st.execute("UPDATE users SET is_active=FALSE WHERE user_id=1");
            assertThrows(SecurityException.class,()->EmployeeSocialProfiles.save(c,1,change));
            assertThrows(SecurityException.class,()->EmployeeAccountService.profile(c,1));
            assertThrows(SecurityException.class,()->EmployeeAccountService.saveNickname(c,1,"Denied"));
        }
    }
}

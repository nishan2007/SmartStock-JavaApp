package services;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SocialMediaAccessTest {
    @Test void disabledAndCrossBranchFailClosed() {
        String token="social_"+ "b".repeat(64);
        Properties p=new Properties();
        p.setProperty("location","1");
        p.setProperty("sha256",LanSecurity.sha256(token));
        assertNull(SocialMediaAccess.verify(p,1,token));
        p.setProperty("enabled","true");
        assertNull(SocialMediaAccess.verify(p,2,token));
        assertNull(SocialMediaAccess.verify(p,1,null));
        assertNull(SocialMediaAccess.verify(p,1,token.replace('b','c')));
        assertEquals(1,SocialMediaAccess.verify(p,1,token).location());
    }
    @Test void blocksOverridesAndWrites() {
        for(String body:List.of("{'operation':'edit'}","{'operation':'search','locationId':2}",
                "{'operation':'employee','alias':'x','userId':123}","{'operation':'photo','url':'file:'}",
                "{'operation':'search','photoId':4}","{'operation':'employee','alias':'*'}",
                "{'operation':'search','offset':0.7}"))
            assertThrows(IllegalArgumentException.class,()->SocialMediaAccess.validate(JsonParser.parseString(body).getAsJsonObject()));
        assertEquals("search",SocialMediaAccess.validate(JsonParser.parseString("{'operation':'search','query':'mug'}").getAsJsonObject()));
    }
    @Test void redactsPrivateAndAmbiguousFields() {
        var data=SocialMediaAccess.project(Map.of("cost",4,"vendor","test","name","mug","quantity",3,"price",50,"pricing_type","AREA"));
        assertEquals(Map.of("name","mug","pricing_type","AREA"),data);
    }
}

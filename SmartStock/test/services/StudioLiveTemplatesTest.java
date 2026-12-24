package services;

import com.google.gson.JsonObject;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StudioLiveTemplatesTest {
    private final StudioLiveTemplates server=new StudioLiveTemplates();
    private final StudioLiveTemplates.Key key=new StudioLiveTemplates.Key("BADGE",1,UUID.randomUUID(),1);
    private final StudioLiveTemplates.Editor first=editor(),second=editor();
    private static StudioLiveTemplates.Editor editor(){return new StudioLiveTemplates.Editor(UUID.randomUUID(),UUID.randomUUID());}
    private JsonObject call(StudioLiveTemplates.Editor who,JsonObject last,String data,long time){
        var body=new JsonObject();
        body.addProperty("action",last==null?"LIVE_JOIN":"LIVE_SYNC");
        if(last!=null){
            body.add("epoch",last.get("epoch"));body.add("version",last.get("version"));
        }
        if(data!=null){
            var changes=new JsonObject();changes.addProperty("values",data);
            body.add("changes",changes);
        }
        return server.exchange(key,who,body,time);
    }
    private void leave(StudioLiveTemplates.Editor who){
        var body=new JsonObject();body.addProperty("action","LIVE_LEAVE");
        server.exchange(key,who,body,10);
    }
    @Test void managerJoinsEditsAndKeepsDetailsUntilLastClose(){
        var a=call(first,null,"{}",0);
        a=call(first,a,"Filled",1);
        var b=call(second,null,"{}",2);
        assertEquals("Filled",b.getAsJsonObject("changes").get("values").getAsString());
        assertEquals(2,b.get("editors").getAsInt());
        b=call(second,b,"Corrected",3);
        var stale=call(first,a,"Stale",4);
        assertFalse(stale.get("accepted").getAsBoolean());
        assertEquals("Corrected",stale.getAsJsonObject("changes").get("values").getAsString());
        leave(first);
        assertEquals(1,call(second,b,null,11).get("editors").getAsInt());
        leave(second);
        var fresh=call(first,null,"{}",12);
        assertTrue(fresh.get("accepted").getAsBoolean());
        assertNotEquals(a.get("epoch"),fresh.get("epoch"));
        assertTrue(call(second,b,"old",13).get("expired").getAsBoolean());
    }
    @Test void disconnectedClientCannotReseedExpiredBadgeOrReadAnotherStore(){
        var a=call(first,null,"Private",0);
        var body=new JsonObject();body.addProperty("action","LIVE_SYNC");
        body.add("epoch",a.get("epoch"));body.add("version",a.get("version"));
        var other=new StudioLiveTemplates.Key("BADGE",1,key.template(),2);
        assertTrue(server.exchange(other,first,body,1).get("expired").getAsBoolean());
        assertTrue(call(second,a,null,1).get("expired").getAsBoolean());
        assertTrue(call(first,a,"Private",StudioLiveTemplates.TIMEOUT).get("expired").getAsBoolean());
        assertTrue(call(second,null,"{}",40000).get("accepted").getAsBoolean());
    }
}

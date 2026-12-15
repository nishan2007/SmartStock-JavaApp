package gy.deckers.studio;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SharedDocumentLibraryTest {
    private final SharedDocumentLibrary.Store store=new SharedDocumentLibrary.Store(1,"First");
    private final String id=UUID.randomUUID().toString();
    private final String revision=UUID.randomUUID().toString();
    private final byte[] data="same bytes".getBytes();

    @Test void oldServerCannotBeMistakenForAnEmptyCatalog(){
        var client=new SharedDocumentLibrary(request->{
            var reply=new JsonObject();
            reply.addProperty("kind","DOCUMENTS");
            return reply;
        });
        assertTrue(assertThrows(IOException.class,client::list).getMessage().contains("Update"));
    }

    @Test void lostReplyCannotConfirmAnUnrelatedSaveWithTheSameContent()throws Exception{
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        var original=new SharedDocumentLibrary.Entry(id,store,"Letter",hash,data.length,false,
                "2026-01-01T00:00:00Z",4,revision);
        String upload=UUID.randomUUID().toString();
        var reply=new JsonObject();
        reply.addProperty("name","Letter");
        reply.addProperty("sha256",hash);
        reply.addProperty("template",false);
        reply.addProperty("id",id);
        reply.addProperty("storageStoreId",1);
        reply.addProperty("kind","DOCUMENTS");
        reply.addProperty("updatedAt","2026-01-02T00:00:00Z");
        reply.addProperty("editorId",5);
        reply.addProperty("size",data.length);
        reply.addProperty("revision",UUID.randomUUID().toString());
        var client=new SharedDocumentLibrary(request->{
            var result=new JsonObject();
            switch(request.get("action").getAsString()){
                case "BEGIN"->{
                    assertEquals(revision,request.get("expected").getAsString());
                    assertEquals(hash,request.get("sha256").getAsString());
                    result.addProperty("uploadId",upload);
                }
                case "CHUNK","ABORT"->assertEquals(upload,request.get("uploadId").getAsString());
                case "FINISH"->throw new IOException("No reply");
                case "GET"->{return reply;}
                default->fail("Unexpected operation");
            }
            return result;
        });
        assertEquals("No reply",assertThrows(IOException.class,
                ()->client.save(data,original,store,"Letter",false,()->true)).getMessage());
        reply.addProperty("revision",upload);
        assertEquals(upload,client.save(data,original,store,"Letter",false,()->true).revision());
    }
}

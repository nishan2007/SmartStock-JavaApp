package services;

import com.google.gson.*;
import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static services.StudioUploadTransfer.*;

class StudioDocumentTest {
    @TempDir Path root;
    static final long NOW=Instant.parse("2026-11-19T17:00:00Z").toEpochMilli();
    static final Clock CLOCK=Clock.fixed(Instant.ofEpochMilli(NOW),ZoneOffset.UTC);
    static final byte[] PDF="%PDF-1.7\nDocument".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    static JsonObject manifest(UUID id)throws Exception{
        return new Gson().toJsonTree(Map.of("id",id,"storeId",1,"chunkSize",CHUNK,"submittedAt",NOW,"expiresAt",NOW+KEEP,
            "sender",Map.of("name","A guest","guest",true),"notes","Print two","count",1,
            "files",List.of(Map.of("name","letter.pdf","size",PDF.length,"digests",List.of(sha256(PDF)))))).getAsJsonObject();
    }
    @Test void boundaries(){
        assertTrue(StudioDeviceEnrollmentService.allowedPath(StudioDocumentQueue.PATH));
        assertFalse(StudioDeviceEnrollmentService.allowedPath(StudioDocumentQueue.PATH+"/other"));
        for(String safe:List.of("account","auth/session","auth/password","auth/verify"))assertTrue(StorefrontWebServer.accountRoute(safe));
        for(String restricted:List.of("quote","checkout","proof-decision","auth/other"))assertFalse(StorefrontWebServer.accountRoute(restricted));
        for(String unsafe:List.of("../a.pdf","nul.txt","file.js.png","app.exe","u.docm","<html>.pdf","img.jpg:ads"))
            assertThrows(IllegalArgumentException.class,()->StudioUploadScanner.extension(unsafe));
    }
    @Test void rejectCrossStoreStaleAndMismatchedParts()throws Exception{
        UUID id=UUID.randomUUID();var body=manifest(id);
        assertThrows(IllegalArgumentException.class,()->parse(body,id,2,CLOCK));
        assertThrows(IllegalArgumentException.class,()->parse(body,id,1,Clock.offset(CLOCK,Duration.ofDays(14))));
        Batch batch=parse(body,id,1,CLOCK);
        assertThrows(IOException.class,()->receive(root,batch,CLOCK,(i,p,n)->new byte[n],(f,name)->true));
        assertThrows(IOException.class,()->receive(root,batch,CLOCK,(i,p,n)->PDF,(f,name)->{throw new IOException("Scanner offline");}));
        var result=receive(root,batch,CLOCK,(i,p,n)->{throw new AssertionError("Must resume");},(f,name)->false);
        assertTrue(result.get(0).blocked());
        assertFalse(Files.exists(file(folder(root,1,false,id),0)));
    }
    @Test void acceptedBytesAndVerifiedArchive()throws Exception{
        UUID id=UUID.randomUUID();Batch batch=parse(manifest(id),id,1,CLOCK);
        var accepted=receive(root,batch,CLOCK,(i,p,n)->PDF,StudioUploadScanner::matches);
        Path temp=folder(root,1,false,id),archive=folder(root,1,true,id);
        assertEquals(sha256(PDF),accepted.get(0).sha256());
        assertThrows(IOException.class,()->archive(temp,archive,0,"0".repeat(64)));
        archive(temp,archive,0,accepted.get(0).sha256());remove(temp);
        assertArrayEquals(PDF,Files.readAllBytes(file(archive,0)));
        assertThrows(IllegalArgumentException.class,()->chunk(archive,0,PDF.length,1));
        assertArrayEquals(PDF,Base64.getDecoder().decode(chunk(archive,0,PDF.length,0).get("bytes").getAsString()));
    }
    @Test void blockMasqueradingFilesActiveSvgAndArchiveTraversal()throws Exception{
        Path file=root.resolve("test");
        Files.writeString(file,"MZ executable");
        assertFalse(StudioUploadScanner.matches(file,"a.txt"));assertFalse(StudioUploadScanner.matches(file,"a.pdf"));
        Files.writeString(file,"<svg><script>alert(0)</script></svg>");assertFalse(StudioUploadScanner.matches(file,"x.svg"));
        Files.writeString(file,"<svg><path d='M0 0'/></svg>");assertTrue(StudioUploadScanner.matches(file,"x.svg"));
        for(String name:List.of("../test.pdf","file.exe","folder/test.pdf")){
            try(var zip=new ZipOutputStream(Files.newOutputStream(file))){zip.putNextEntry(new ZipEntry(name));zip.write(PDF);zip.closeEntry();}
            assertEquals(name.equals("folder/test.pdf"),StudioUploadScanner.matches(file,"docs.zip"));
            assertFalse(StudioUploadScanner.matches(file,"docs.docx"));
        }
    }
    @Test void accountContactChallengeAndPasswordRevocation()throws Exception{
        var config=new StorefrontConfig("https://shop.test","test-only",new byte[32],8444,"test-instance",false);
        var coordinator=new CustomerWebAuthTest.Coordinator();
        String[] code={""};
        var auth=new CustomerWebAuth(config,coordinator.store(),(email,value,action)->code[0]=value);
        var body=CustomerWebAuthTest.input("customer@example.test");
        auth.execute("activate",body,"ip");body.addProperty("code",code[0]);
        var session=auth.execute("verify",body,"ip");
        body.addProperty("currentPassword",body.get("password").getAsString());
        body.addProperty("displayName","Sam");body.addProperty("contactEmail","contact@example.test");body.addProperty("contactPhone","6123457");
        auth.manage("profile",session,body,"ip");auth.validateSession(session);
        assertFalse(session.has("displayName"));
        body.addProperty("code","bad");assertThrows(IllegalArgumentException.class,()->auth.manage("profile-confirm",session,body,"ip"));
        body.addProperty("code",code[0]);auth.manage("profile-confirm",session,body,"ip");
        auth.validateSession(session);assertEquals("Sam",session.get("displayName").getAsString());
        assertEquals("customer@example.test",session.get("email").getAsString());
        assertThrows(IllegalArgumentException.class,()->auth.manage("profile-confirm",session,body,"ip"));
        body.addProperty("password","a different secret phrase");
        var next=auth.manage("password",session,body,"ip");
        assertThrows(EmploymentPortalCloud.AuthFailure.class,()->auth.validateSession(session));auth.validateSession(next);
    }
    @Test void onlyCustomerSafeRewardsFields(){
        var json=JsonParser.parseString("{\"value\":35,\"points\":35,\"settings\":{},\"history\":[{\"at\":\"now\",\"kind\":\"EARN\",\"points\":35,\"reason\":\"private\"}]}").getAsJsonObject();
        var result=CustomerDashboard.rewards(json);assertFalse(result.has("settings"));assertFalse(result.toString().contains("private"));
        assertEquals(35,result.get("points").getAsInt());
    }
}

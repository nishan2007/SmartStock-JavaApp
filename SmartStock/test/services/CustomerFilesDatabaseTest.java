package services;

import com.google.gson.JsonObject;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

class CustomerFilesDatabaseTest {
    @Test void independentPhotoPlacements()throws Exception{
        assertTrue(DeckersScreens.allows("CUSTOMERS","customers/files",new JsonObject()));
        assertFalse(DeckersScreens.allows("PHONE_MINUTES","customers/files",new JsonObject()));
        var source=new java.awt.image.BufferedImage(200,100,2);
        var g=source.createGraphics();
        g.setColor(java.awt.Color.RED);g.fillRect(0,0,100,100);
        g.setColor(java.awt.Color.BLUE);g.fillRect(100,0,100,100);g.dispose();
        var left=CustomerPhotoFrames.crop(source,new CustomerPhotoFrames.Frame(0,.5,1),100,100);
        var right=CustomerPhotoFrames.crop(source,new CustomerPhotoFrames.Frame(1,.5,2),60,100);
        assertEquals(java.awt.Color.RED.getRGB(),javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(left)).getRGB(50,50));
        assertEquals(java.awt.Color.BLUE.getRGB(),javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(right)).getRGB(30,50));
        assertThrows(IllegalArgumentException.class,()->new CustomerPhotoFrames.Frame(0,0,5));
    }
    @Test void limitsAndPreviews()throws Exception{
        for(String extension:"jpg jpeg png gif webp tif tiff svg pdf ai eps psd cdr zip doc docx ppt pptx xls xlsx".split(" "))
            assertEquals("logo."+extension,CustomerFiles.validate("logo."+extension,CustomerFiles.LIMIT));
        for(String name:List.of("../logo.jpg","logo.exe","logo.jpg.exe","a\\b.png","x\n.jpg","bad:logo.ai"))
            assertThrows(IllegalArgumentException.class,()->CustomerFiles.validate(name,1));
        assertThrows(IllegalArgumentException.class,()->CustomerFiles.validate("logo.pdf",CustomerFiles.LIMIT+1));
        assertThrows(IllegalArgumentException.class,()->CustomerFiles.validate("logo.pdf",0));
        Path temp=Files.createTempFile("logo-test-", ".png");
        try{
            var image=new java.awt.image.BufferedImage(1800,600,java.awt.image.BufferedImage.TYPE_INT_ARGB);
            javax.imageio.ImageIO.write(image,"png",temp.toFile());
            byte[] original=Files.readAllBytes(temp);
            var preview=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(CustomerFiles.thumbnail(temp)));
            assertTrue(preview.getWidth()<=320);
            assertEquals(0,preview.getRGB(0,0));
            assertArrayEquals(original,Files.readAllBytes(temp));
        }finally{Files.deleteIfExists(temp);}
    }
    private static Map<String,Object> request(Connection c,int account,int user,String op,UUID id,Object... params)throws Exception{
        JsonObject b=new JsonObject();
        b.addProperty("customerId",account);b.addProperty("id",id.toString());b.addProperty("op",op);
        for(int i=0;i<params.length;i+=2)b.addProperty(params[i].toString(),params[i+1].toString());
        var result=CustomerFiles.handle(c,user,990,b);
        c.commit();return result;
    }
    @Test
    @EnabledIfSystemProperty(named="smartstock.test.filesDatabaseUrl",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/customer_files_test")
    void roundTrip()throws Exception{
        try(var c=DriverManager.getConnection(System.getProperty("smartstock.test.filesDatabaseUrl"),"postgres","")){
            SchemaContractService.installLocalBaseline(c);
            c.setAutoCommit(false);
            try(var s=c.createStatement()){
                s.execute("INSERT INTO users(user_id,username,full_name,role_id,is_active) VALUES(990,'files-admin','Files Admin',1,true)");
                s.execute("INSERT INTO locations(location_id,name) VALUES(990,'Files fixture')");
                s.execute("INSERT INTO customer_accounts(customer_id,name) VALUES(990,'First'),(991,'Second')");
            }
            var id=UUID.randomUUID();
            int size=Integer.getInteger("smartstock.test.fileSize",CustomerFiles.CHUNK+23);
            assertThrows(LanCustomerAccountService.RuleViolation.class,()->request(c,990,989,"list",id));
            var hash=java.security.MessageDigest.getInstance("SHA-256");
            request(c,990,990,"begin",id,"name","logo.psd","size",size);
            for(int i=0;i<size;i+=CustomerFiles.CHUNK){
                byte[] data=new byte[Math.min(size-i,CustomerFiles.CHUNK)];
                new Random(i).nextBytes(data);
                hash.update(data);
                String part=Base64.getEncoder().encodeToString(data);
                request(c,990,990,"chunk",id,"offset",i,"bytes",part);
                if(i==0){
                    request(c,990,990,"chunk",id,"offset",i,"bytes",part);
                    assertEquals((long)data.length,request(c,990,990,"begin",id,"name","logo.psd","size",size).get("offset"));
                    assertEquals(List.of(),request(c,990,990,"list",id).get("files"));
                }
            }
            String expected=HexFormat.of().formatHex(hash.digest());
            assertEquals(expected,request(c,990,990,"finish",id,"hash",expected).get("hash"));
            assertThrows(IllegalArgumentException.class,()->request(c,991,990,"read",id,"offset",0));
            request(c,990,990,"rename",id,"name","Logo master.psd");
            for(int i=0;i<size;i+=CustomerFiles.CHUNK)
                hash.update(Base64.getDecoder().decode((String)request(c,990,990,"read",id,"offset",i).get("bytes")));
            assertEquals(expected,HexFormat.of().formatHex(hash.digest()));
            var logo=UUID.randomUUID();
            var png=new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(10,10,2),"png",png);
            request(c,990,990,"begin",logo,"name","art.png","size",png.size());
            request(c,990,990,"chunk",logo,"offset",0,"bytes",Base64.getEncoder().encodeToString(png.toByteArray()));
            request(c,990,990,"finish",logo);
            assertFalse(request(c,990,990,"preview",logo).get("bytes").toString().isEmpty());
            if(Boolean.getBoolean("smartstock.test.isolatedFilesHome")){
                assertTrue(request(c,990,990,"photo",logo).get("photo").toString().startsWith("smartstock-asset:"));
                assertFalse(request(c,990,990,"avatar",logo).get("bytes").toString().isEmpty());
                var body=new JsonObject();
                body.addProperty("op","frame");body.addProperty("id",logo.toString());body.addProperty("customerId",990);
                body.add("circle",com.google.gson.JsonParser.parseString("{\"x\":0,\"y\":0.5,\"zoom\":1}"));
                body.add("card",com.google.gson.JsonParser.parseString("{\"x\":1,\"y\":0.5,\"zoom\":2}"));
                var profile=CustomerFiles.handle(c,990,990,body).get("photo");
                c.commit();
                var card=request(c,990,990,"card",logo).get("photo");
                assertNotEquals(profile,card);
                assertTrue(card.toString().startsWith("smartstock-asset:"));
                var saved=request(c,990,990,"frames",logo);
                assertTrue(saved.get("frames").toString().contains("circle"));
                assertArrayEquals(png.toByteArray(),Base64.getDecoder().decode(request(c,990,990,"read",logo,"offset",0).get("bytes").toString()));
                request(c,990,990,"clear",logo);
                assertEquals("",request(c,990,990,"list",logo).get("photo"));
            }
            var copy=Files.createTempFile("order-test-", ".png");
            try{
                assertThrows(IllegalArgumentException.class,()->CustomerFiles.copyForOrder(c,991,990,990,logo,"art.png",png.size(),copy));
                CustomerFiles.copyForOrder(c,990,990,990,logo,"art.png",png.size(),copy);
                request(c,990,990,"delete",logo);
                assertArrayEquals(png.toByteArray(),Files.readAllBytes(copy));
            }finally{Files.deleteIfExists(copy);}
            var second=UUID.randomUUID();
            request(c,990,990,"begin",second,"name","Logo master.psd","size",1);
            request(c,990,990,"chunk",second,"offset",0,"bytes","AA==");
            request(c,990,990,"finish",second);
            assertEquals(2,((List<?>)request(c,990,990,"list",id).get("files")).size());
            request(c,990,990,"delete",second);
            assertEquals(1,((List<?>)request(c,990,990,"list",id).get("files")).size());
        }
    }
}

package services;

import com.google.gson.JsonObject;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;

/** Authenticated, store-local library. Caller owns the transaction. */
public final class CustomerFiles {
    public static final long LIMIT=500L*1024*1024;
    public static final int CHUNK=512*1024;
    private static final Set<String> TYPES=Set.of("jpg","jpeg","png","gif","webp","tif","tiff","svg","pdf","ai","eps","psd","cdr","zip","doc","docx","ppt","pptx","xls","xlsx");
    private CustomerFiles(){}

    static String extension(String name){
        return name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
    }
    public static String validate(String name,long size){
        if(size<1 || size>LIMIT)throw new IllegalArgumentException("Choose a nonempty file up to 500 MB.");
        if(name.length()>180 || !name.equals(name.strip()) || name.startsWith(".") || name.contains("..")
                || name.matches("(?s).*[\\p{Cntrl}\\\\/:*?\"<>|].*") || !name.contains(".") || !TYPES.contains(extension(name)))
            throw new IllegalArgumentException("Use a supported artwork, image, ZIP or document filename up to 180 characters.");
        return name;
    }
    private static String field(JsonObject b,String key){
        if(!b.has(key)||!b.get(key).isJsonPrimitive())throw new IllegalArgumentException("Missing "+key);
        return b.get(key).getAsString();
    }
    private static PreparedStatement query(Connection c,String sql,Object... args)throws SQLException{
        var p=c.prepareStatement(sql);
        for(int i=0;i<args.length;i++)p.setObject(i+1,args[i]);
        return p;
    }
    private static void update(Connection c,String sql,Object... args)throws SQLException{
        try(var p=query(c,sql,args)){p.executeUpdate();}
    }
    static Map<String,Object> orderFiles(Connection c,int user,int store,JsonObject b)throws Exception{
        if(!"list".equals(field(b,"op")))throw new IllegalArgumentException("Choose a saved file.");
        return handle(c,user,store,b);
    }
    static Map<String,Object> handle(Connection c,int user,int store,JsonObject b)throws Exception{
        LanCustomerAccountService.require(c,user,"CUSTOMER_ACCOUNTS");
        int customer=Integer.parseInt(field(b,"customerId"));
        String op=field(b,"op");
        LanCustomerAccountService.requireVisible(c,customer,store);
        String photo;
        try(var p=query(c,"SELECT coalesce(customer_photo_url,'') FROM customer_accounts WHERE customer_id=? AND internal_expense_location_id IS NULL AND NOT EXISTS (SELECT 1 FROM customer_account_merges WHERE source_customer_id=?)",customer,customer);
            var r=p.executeQuery()){
            if(!r.next())throw new IllegalArgumentException("Select a saved customer account.");
            photo=r.getString(1);
        }
        if(op.equals("list")){
            var files=new ArrayList<Map<String,Object>>();
            try(var p=query(c,"SELECT file_id,filename,size_bytes,completed_at,sha256,preview IS NOT NULL,photo_ref FROM customer_files WHERE customer_id=? AND completed_at IS NOT NULL ORDER BY completed_at DESC",customer);
                var r=p.executeQuery()){
                while(r.next())files.add(Map.of("id",r.getString(1),"name",r.getString(2),"size",r.getLong(3),
                        "date",r.getTimestamp(4).toInstant().toString(),"hash",r.getString(5),"preview",r.getBoolean(6),"profile",photo.equals(r.getString(7))));
            }
            return Map.of("files",files,"photo",photo);
        }
        if(op.equals("clear")){
            setPhoto(c,customer,"");
            return Map.of("photo","");
        }
        if(op.equals("card")){
            try(var p=query(c,"SELECT card_photo_ref FROM customer_files WHERE customer_id=? AND photo_ref=? AND card_photo_ref IS NOT NULL",customer,photo);
                var r=p.executeQuery()){
                return Map.of("photo",r.next()?r.getString(1):photo);
            }
        }
        if(op.equals("avatar")){
            // Only return a preview for the authorized account.
            if(!photo.isBlank()){
                try(var p=query(c,"SELECT coalesce(profile_preview,preview) FROM customer_files WHERE customer_id=? AND photo_ref=?",customer,photo);var r=p.executeQuery()){
                    if(r.next())return bytes(r.getBytes(1));
                }
                if(ImageAssetReference.isAssetReference(photo)){
                    var asset=ServerImageAssetService.load(photo);
                    if(asset!=null && asset.bytes().length<1024*1024)return bytes(asset.bytes());
                }
            }
            return Map.of("bytes","");
        }
        UUID id=UUID.fromString(field(b,"id"));
        if(op.equals("begin")){
            long size=Long.parseLong(field(b,"size"));
            String name=validate(field(b,"name"),size);
            update(c,"DELETE FROM customer_files WHERE completed_at IS NULL AND updated_at<now()-interval '7 days'");
            update(c,"INSERT INTO customer_files(file_id,customer_id,uploaded_by,filename,size_bytes) VALUES (?,?,?,?,?) ON CONFLICT DO NOTHING",id,customer,user,name,size);
        }
        boolean writing=!Set.of("read","preview","frames").contains(op);
        try(var p=query(c,"SELECT filename,size_bytes,received,uploaded_by,sha256,photo_ref FROM customer_files WHERE file_id=? AND customer_id=?"+(writing?" FOR UPDATE":""),id,customer);
            var r=p.executeQuery()){
            if(!r.next())throw new IllegalArgumentException("File unavailable. Refresh the customer.");
            String name=r.getString(1),hash=r.getString(5),ref=r.getString(6);
            long size=r.getLong(2),offset=r.getLong(3);
            if(hash==null && r.getInt(4)!=user)throw new IllegalArgumentException("Upload unavailable.");
            if(op.equals("begin")){
                if(!name.equals(field(b,"name"))||size!=b.get("size").getAsLong()||r.getInt(4)!=user)
                    throw new IllegalArgumentException("Upload does not match.");
                return Map.of("offset",offset);
            }
            if(op.equals("finish")){
                if(offset!=size)throw new IllegalArgumentException("Upload incomplete.");
                if(hash==null)hash=finish(c,id,name,size,b);
                return Map.of("hash",hash);
            }
            if(op.equals("chunk") && hash==null){
                long start=Long.parseLong(field(b,"offset"));
                byte[] data=Base64.getDecoder().decode(field(b,"bytes"));
                if(start<0 || start%CHUNK!=0 || start>offset || data.length!=Math.min(CHUNK,size-start) || data.length==0)
                    throw new IllegalArgumentException("Invalid upload offset or size.");
                if(start==offset){
                    update(c,"INSERT INTO customer_file_chunks VALUES (?,?,?)",id,start,data);
                    offset+=data.length;
                    update(c,"UPDATE customer_files SET received=?,updated_at=now() WHERE file_id=?",offset,id);
                }else if(!Arrays.equals(data,chunk(c,id,start)))throw new IllegalArgumentException("The file changed. Restart the upload.");
                return Map.of("offset",offset);
            }
            if(hash==null)throw new IllegalArgumentException("Upload incomplete.");
            switch(op){
                case "read": return bytes(chunk(c,id,Long.parseLong(field(b,"offset"))));
                case "rename":
                    String newName=validate(field(b,"name"),size);
                    if(!extension(name).equals(extension(newName)))throw new IllegalArgumentException("Keep the file extension.");
                    update(c,"UPDATE customer_files SET filename=? WHERE file_id=?",newName,id);
                    break;
                case "delete":
                    update(c,"UPDATE customer_accounts SET customer_photo_url='' WHERE customer_id=? AND customer_photo_url=?",customer,ref);
                    update(c,"DELETE FROM customer_files WHERE file_id=?",id);
                    break;
                case "frames":
                    try(var q=query(c,"SELECT photo_frames::text FROM customer_files WHERE file_id=?",id);var row=q.executeQuery()){
                        row.next();
                        var rect=CustomerPhotoFrames.cardBounds(c,customer);
                        return Map.of("width",rect.width,"height",rect.height,"frames",Objects.toString(row.getString(1),"{}"));
                    }
                case "frame":
                    return CustomerPhotoFrames.save(c,id,customer,size,b);
                case "preview": case "photo":
                    byte[] image;
                    try(var q=query(c,"SELECT preview FROM customer_files WHERE file_id=?",id);var row=q.executeQuery()){
                        row.next();image=row.getBytes(1);
                    }
                    if(image==null)throw new IllegalArgumentException("No preview available. Use a PNG or JPEG for the profile.");
                    if(op.equals("preview"))return bytes(image);
                    ref=ServerImageAssetService.storeUpload(c,"CUSTOMER_PHOTO","customer files","customer photos/"+UUID.randomUUID()+".png",
                            "image/png","profile.png","AUTHENTICATED",image);
                    update(c,"UPDATE customer_files SET photo_ref=?,card_photo_ref=NULL,profile_preview=NULL,photo_frames=NULL WHERE file_id=?",ref,id);
                    setPhoto(c,customer,ref);
                    return Map.of("photo",ref);
                default: throw new IllegalArgumentException("Unknown file operation.");
            }
            return Map.of("ok",true);
        }
    }

    static void setPhoto(Connection c,int customer,String ref)throws SQLException{
        update(c,"UPDATE customer_accounts SET customer_photo_url=? WHERE customer_id=?",ref,customer);
    }
    private static Map<String,Object> bytes(byte[] data){
        return Map.of("bytes",Base64.getEncoder().encodeToString(data));
    }
    static byte[] chunk(Connection c,UUID id,long offset)throws SQLException{
        try(var p=query(c,"SELECT payload FROM customer_file_chunks WHERE file_id=? AND byte_offset=?",id,offset);
            var r=p.executeQuery()){
            if(!r.next())throw new IllegalArgumentException("File chunk unavailable.");
            return r.getBytes(1);
        }
    }
    static void copyForOrder(Connection c,int customer,int user,int store,UUID id,String name,long size,Path target)throws Exception{
        LanCustomerAccountService.require(c,user,"CUSTOMER_ACCOUNTS");
        LanCustomerAccountService.requireVisible(c,customer,store);
        try(var p=query(c,"SELECT sha256 FROM customer_files WHERE customer_id=? AND file_id=? AND filename=? AND size_bytes=? AND completed_at IS NOT NULL FOR SHARE",customer,id,name,size);
            var r=p.executeQuery()){
            if(!r.next())throw new IllegalArgumentException("Customer file changed. Choose it again.");
            var digest=MessageDigest.getInstance("SHA-256");
            try(var out=Files.newOutputStream(target)){
                for(long offset=0;offset<size;offset+=CHUNK){
                    var bytes=chunk(c,id,offset);
                    digest.update(bytes);
                    out.write(bytes);
                }
            }
            if(!HexFormat.of().formatHex(digest.digest()).equals(r.getString(1)))throw new IOException("Customer file verification failed.");
        }
    }
    private static String finish(Connection c,UUID id,String name,long size,JsonObject b)throws Exception{
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        boolean raster=Set.of("png","jpg","jpeg","gif","tiff","tif","webp").contains(extension(name));
        Path temp=raster?Files.createTempFile("customer-preview-", ".tmp"):null;
        try{
            try(OutputStream out=raster?Files.newOutputStream(temp):OutputStream.nullOutputStream();
                var p=query(c,"SELECT byte_offset,payload FROM customer_file_chunks WHERE file_id=? ORDER BY byte_offset",id)){
                p.setFetchSize(4);
                long count=0;
                try(var r=p.executeQuery()){
                    while(r.next()){
                        if(r.getLong(1)!=count)throw new IOException("Missing file chunk.");
                        byte[] data=r.getBytes(2);
                        digest.update(data);out.write(data);count+=data.length;
                    }
                }
                if(count!=size)throw new IOException("Incomplete file.");
            }
            String hash=HexFormat.of().formatHex(digest.digest());
            if(b.has("hash")&&!hash.equals(field(b,"hash")))throw new IllegalArgumentException("File verification failed.");
            update(c,"UPDATE customer_files SET sha256=?,preview=?,completed_at=now() WHERE file_id=?",hash,raster?thumbnail(temp):null,id);
            return hash;
        } finally {if(temp!=null)Files.deleteIfExists(temp);}
    }
    static byte[] thumbnail(Path temp){return scaled(temp,320);}
    static byte[] scaled(Path temp,int limit){
        try(var in=ImageIO.createImageInputStream(temp.toFile())){
            var readers=ImageIO.getImageReaders(in);
            if(!readers.hasNext())return null;
            var reader=readers.next();
            try{
                reader.setInput(in,true,true);
                int width=reader.getWidth(0),height=reader.getHeight(0);
                if(width<=0||height<=0||(long)width*height>200_000_000)return null;
                int step=(Math.max(width,height)+limit-1)/limit;
                var param=reader.getDefaultReadParam();
                param.setSourceSubsampling(step,step,0,0);
                BufferedImage image=reader.read(0,param);
                var out=new ByteArrayOutputStream();
                ImageIO.write(image,"png",out);
                return out.toByteArray();
            }finally{reader.dispose();}
        }catch(IOException|RuntimeException unsupported){return null;}
    }
}

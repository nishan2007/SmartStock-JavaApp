package services;

import com.google.gson.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.sql.*;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;

/** The two placements share an immutable original, never a previous crop. */
final class CustomerPhotoFrames {
    private CustomerPhotoFrames(){}
    record Frame(double x,double y,double zoom){
        Frame {
            if(!(x>=0 && x<=1 && y>=0 && y<=1 && zoom>=0.25 && zoom<=4))
                throw new IllegalArgumentException("Invalid photo framing.");
        }
    }
    static Rectangle cardBounds(Connection c,int customer)throws SQLException{
        String sql="""
                SELECT COALESCE(t.customer_card_template_slot,4),
                  (SELECT customer_card_template_layout_data FROM company_customization
                   WHERE btrim(coalesce(customer_card_template_layout_data,''))<>''
                   ORDER BY updated_at DESC NULLS LAST,location_id LIMIT 1)
                FROM customer_accounts a LEFT JOIN customer_types t ON a.customer_type_id=t.customer_type_id
                WHERE a.customer_id=?
                """;
        try(var p=c.prepareStatement(sql)){
            p.setInt(1,customer);
            try(var r=p.executeQuery()){
                if(r.next() && r.getString(2)!=null){
                    try{
                        var templates=JsonParser.parseString(r.getString(2)).getAsJsonObject().getAsJsonArray("templates");
                        var template=templates.get(r.getInt(1)-1).getAsJsonObject();
                        return CustomerCardService.layoutRects(template.get("layoutData").getAsString()).get("photo");
                    }catch(RuntimeException ignored){ /* use the renderer's default slot */ }
                }
            }
        }
        return CustomerCardService.layoutRects("").get("photo");
    }
    static byte[] crop(BufferedImage source,Frame f,int width,int height)throws IOException {
        var canvas=new BufferedImage(width,height,BufferedImage.TYPE_INT_ARGB);
        var g=canvas.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            double scale=Math.max((double)width/source.getWidth(),(double)height/source.getHeight())*f.zoom();
            double w=source.getWidth()*scale,h=source.getHeight()*scale;
            g.translate((width-w)*f.x(),(height-h)*f.y());
            g.scale(scale,scale);
            g.drawImage(source,0,0,null);
        }finally{g.dispose();}
        var bytes=new ByteArrayOutputStream();
        ImageIO.write(canvas,"png",bytes);
        return bytes.toByteArray();
    }
    private static String store(Connection c,byte[] image)throws Exception{
        return ServerImageAssetService.storeUpload(c,"CUSTOMER_PHOTO","customer files","customer photos/"+UUID.randomUUID()+".png",
                "image/png","profile.png","AUTHENTICATED",image);
    }
    private static Frame parse(JsonObject frames,String name){
        try{
            var obj=frames.getAsJsonObject(name);
            return new Frame(obj.get("x").getAsDouble(),obj.get("y").getAsDouble(),obj.get("zoom").getAsDouble());
        }catch(RuntimeException e){throw new IllegalArgumentException("Check both photo frames.");}
    }
    static Map<String,Object> save(Connection c,UUID id,int account,long size,JsonObject b)throws Exception{
        Frame circle=parse(b,"circle"),card=parse(b,"card");
        var rect=cardBounds(c,account);
        Path temp=Files.createTempFile("photo-frame-", ".tmp");
        try{
            try(var out=Files.newOutputStream(temp)){
                for(long pos=0;pos<size;pos+=CustomerFiles.CHUNK)out.write(CustomerFiles.chunk(c,id,pos));
            }
            byte[] data=CustomerFiles.scaled(temp,2048);
            if(data==null)throw new IllegalArgumentException("Choose a readable JPEG or PNG photo.");
            var source=ImageIO.read(new ByteArrayInputStream(data));
            var avatar=crop(source,circle,320,320);
            var cardImage=crop(source,card,rect.width,rect.height);
            String ref=store(c,avatar),cardRef=store(c,cardImage);
            try(var p=c.prepareStatement("UPDATE customer_files SET photo_ref=?,profile_preview=?,card_photo_ref=?,photo_frames=?::jsonb WHERE file_id=? AND customer_id=?")){
                p.setString(1,ref);p.setBytes(2,avatar);p.setString(3,cardRef);
                p.setString(4,new Gson().toJson(Map.of("circle",circle,"card",card)));
                p.setObject(5,id);p.setInt(6,account);
                if(p.executeUpdate()!=1)throw new SQLException("Customer file has moved.");
            }
            CustomerFiles.setPhoto(c,account,ref);
            return Map.of("photo",ref);
        }finally{Files.deleteIfExists(temp);}
    }
}

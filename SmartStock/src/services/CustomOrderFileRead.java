package services;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

/** Applies the same file retention and ownership rules to LAN and cross-store file reads. */
final class CustomOrderFileRead {
    private CustomOrderFileRead() {}

    static Map<String,Object> chunk(Connection c,long order,UUID file,boolean proof,long offset,int length) throws Exception {
        if(offset<0||length<1||length>524288)throw new Failure(400,"Invalid file range.");
        String sql=proof?"""
                SELECT storage_key,filename,content_type,byte_size FROM custom_order_design_proofs
                WHERE proof_id=? AND custom_order_id=? AND deleted_at IS NULL
                AND (decided_at IS NULL OR (status='APPROVED' AND decided_at>now()-interval '3 months')
                     OR (status<>'APPROVED' AND decided_at>now()-interval '30 days'))
                """:"""
                SELECT f.storage_key,f.filename,f.content_type,f.byte_size
                FROM custom_order_files f JOIN custom_orders o ON o.custom_order_id=f.custom_order_id
                WHERE f.file_id=? AND f.custom_order_id=? AND f.removed_at IS NULL AND f.deleted_at IS NULL
                AND (o.status<>'DELIVERED' OR o.delivered_at>now()-interval '30 days')
                """;
        try(var p=c.prepareStatement(sql)){
            p.setObject(1,file);
            p.setLong(2,order);
            try(var r=p.executeQuery()){
                if(!r.next())throw new Failure(404,"File not found.");
                long size=r.getLong(4);
                if(offset>=size)throw new Failure(400,"Invalid file range.");
                byte[] bytes=new byte[(int)Math.min(length,size-offset)];
                try(var channel=FileChannel.open(CustomOrderMediaService.localFile(r.getString(1)),StandardOpenOption.READ)){
                    ByteBuffer buffer=ByteBuffer.wrap(bytes);
                    while(buffer.hasRemaining()&&channel.read(buffer,offset+buffer.position())>0){}
                    if(buffer.hasRemaining())throw new java.io.IOException("The file could not be read.");
                }
                return Map.of("bytesBase64",Base64.getEncoder().encodeToString(bytes),"filename",r.getString(2),
                        "contentType",r.getString(3),"totalBytes",size);
            }
        }
    }

    static final class Failure extends Exception {
        final int status;
        Failure(int status,String message) { super(message);this.status=status; }
    }
}

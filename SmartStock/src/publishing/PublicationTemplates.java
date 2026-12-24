package publishing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Portable templates include explicitly saved records, but never order associations. */
public final class PublicationTemplates {
  private PublicationTemplates() {}
  public static Publication clean(Publication source){
    Publication p=source.copy();p.title=p.title.strip();p.template=true;p.orderId=null;p.lineId=null;p.validate();return p;
  }
  public static void requireTemplate(Publication p){
    p.validate();if(!p.template||p.orderId!=null||p.lineId!=null)
      throw new IllegalArgumentException("Only reusable templates without order links may be shared.");
  }
  public static String fingerprint(Publication p)throws Exception{
    requireTemplate(p);
    Map<String,byte[]> hashes = new TreeMap<>();
    for(String id:p.assetIds()){
      MessageDigest asset=MessageDigest.getInstance("SHA-256");
      try(var input=p.openAsset(id)){byte[] buffer=new byte[1024*1024];int n;while((n=input.read(buffer))!=-1)asset.update(buffer,0,n);}
      hashes.put(id,asset.digest());
    }
    return fingerprint(p,hashes);
  }

  static String fingerprint(Publication p, Map<String,byte[]> hashes)throws Exception{
    MessageDigest digest=MessageDigest.getInstance("SHA-256");
    digest.update(Publication.JSON.toJson(p).getBytes(StandardCharsets.UTF_8));
    for(String id:new TreeSet<>(hashes.keySet())){
      digest.update(("\n"+id+"\n").getBytes(StandardCharsets.UTF_8));
      digest.update(hashes.get(id));
    }
    return HexFormat.of().formatHex(digest.digest());
  }
}

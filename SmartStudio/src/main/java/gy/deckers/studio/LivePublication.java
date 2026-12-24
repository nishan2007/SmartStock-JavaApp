package gy.deckers.studio;

import publishing.Publication;
import java.io.IOException;
import java.util.*;

/** Worker-side encoding. History snapshots share unchanged pages by identity. */
final class LivePublication {
    record Draft(int page,int index,String text){}
    record Rows(List<String> columns,List<Map<String,String>> values){}
    private final Set<String> originalAssets;
    private Map<Publication.Page,String> pages=new IdentityHashMap<>();
    private Map<String,String> files=Map.of();

    LivePublication(Set<String> originalAssets){this.originalAssets=Set.copyOf(originalAssets);}

    Map<String,String> encode(Publication snapshot,String title,Rows rows,Draft draft)throws IOException{
        var state=new LinkedHashMap<String,String>();
        var header=snapshot.copyWithoutPages();
        header.title=title;
        header.smartDrive=null;
        header.sublimationResumePage=null;
        header.mergeColumns=rows.columns();
        header.mergeRows=rows.values();
        state.put("design",Publication.JSON.toJson(header));
        state.put("pageCount",Integer.toString(snapshot.pages.size()));
        var used=new IdentityHashMap<Publication.Page,String>();
        for(int i=0;i<snapshot.pages.size();i++){
            var page=snapshot.pages.get(i);
            String encoded=pages.get(page);
            if(draft!=null&&draft.page()==i){
                var copy=page.copy();
                copy.objects.get(draft.index()).text=draft.text();
                encoded=Publication.JSON.toJson(copy);
            }else{
                if(encoded==null)encoded=Publication.JSON.toJson(page);
                used.put(page,encoded);
            }
            state.put("page."+i,encoded);
        }
        pages=used;
        var retained=new HashMap<String,String>();
        for(String id:snapshot.assetIds())if(!originalAssets.contains(id)){
            String data=snapshot.assets.get(id);
            if(data==null){
                data=files.get(id);
                if(data==null){
                    if(snapshot.assetSize(id)>10*1024*1024)throw new IOException("Save and reopen to share large artwork");
                    data=Base64.getEncoder().encodeToString(snapshot.assetBytes(id));
                }
                retained.put(id,data);
            }
            state.put("asset."+id,data);
        }
        files=retained;
        return state;
    }

    static Publication decode(Map<String,String> next,Map<String,String> local)throws IOException{
        var incoming=Publication.JSON.fromJson(next.get("design"),Publication.class);
        if(next.containsKey("pageCount")){
            int count=Integer.parseInt(next.get("pageCount"));
            if(count<1||count>500)throw new IOException("Invalid live page count");
            incoming.pages.clear();
            for(int i=0;i<count;i++)
                incoming.pages.add(Publication.JSON.fromJson(next.get("page."+i),Publication.Page.class));
        }
        for(var entry:next.entrySet())if(entry.getKey().startsWith("asset.")){
            if(!entry.getValue().equals(local.get(entry.getKey())))Base64.getDecoder().decode(entry.getValue());
            incoming.assets.put(entry.getKey().substring(6),entry.getValue());
        }
        incoming.validate();
        return incoming;
    }
}

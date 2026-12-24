package gy.deckers.studio;

import publishing.Publication;
import publishing.PublicationImport;
import javax.swing.*;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.List;

/** EDT-owned cache. Workers receive immutable asset references, never the live design. */
final class CanvasImages {
    private static final long ACTIVE_PIXELS=16L*1024*1024, NEIGHBOUR_PIXELS=4L*1024*1024;
    private final Map<String,BufferedImage> ready=new HashMap<>();
    private final Map<String,Integer> resolution=new HashMap<>();
    private final Runnable repaint;
    private final javax.swing.Timer idle=new javax.swing.Timer(400,e->load(true));
    private Publication source;
    private int page=-1;
    private Set<String> active=Set.of();
    private SwingWorker<Void,Decoded> worker;
    private record Decoded(String id,BufferedImage image){}
    CanvasImages(Runnable repaint){this.repaint=repaint;idle.setRepeats(false);}

    void clear(){
        idle.stop();
        if(worker!=null)worker.cancel(true);
        worker=null;source=null;page=-1;active=Set.of();ready.clear();resolution.clear();
    }

    private static void collect(Publication p,int index,Set<String> ids){
        if(index<0||index>=p.pages.size())return;
        var current=p.pages.get(index);
        for(var item:current.objects)if(!item.hidden&&!item.asset.isBlank())ids.add(item.asset);
        for(var master:p.masters)if(master.name.equals(current.master))
            for(var item:master.objects)if(!item.hidden&&!item.asset.isBlank())ids.add(item.asset);
    }

    void show(Publication document,int index){
        var requested=new LinkedHashSet<String>();
        collect(document,index,requested);
        if(document==source&&page==index&&requested.equals(active))return;
        if(document!=source)clear();
        else if(worker!=null)worker.cancel(true);
        idle.stop();source=document;page=index;
        active=requested;
        ready.keySet().retainAll(active);
        resolution.keySet().retainAll(active);
        load(false);
    }

    BufferedImage get(String id){return ready.get(id);}

    private void load(boolean adjacent){
        if(source==null)return;
        Set<String> ids=new LinkedHashSet<>();
        if(adjacent){
            collect(source,page+1,ids);
            collect(source,page-1,ids);
            ids.removeAll(active);
            if(ids.size()>32)return;
        }else ids.addAll(active);
        long budget=adjacent?NEIGHBOUR_PIXELS:ACTIVE_PIXELS;
        int bound=Math.min(2048,(int)Math.sqrt(budget/Math.max(1,ids.size())));
        // Upgrade small prefetched images when their page becomes active.
        if(!adjacent)ready.entrySet().removeIf(entry->{
            var image=entry.getValue();
            return Math.max(image.getWidth(),image.getHeight())>bound;
        });
        var inputs=new Publication();
        ids.removeIf(id->ready.containsKey(id)&&resolution.getOrDefault(id,0)>=bound);
        for(String id:ids){
            if(source.assetFiles.containsKey(id))inputs.assetFiles.put(id,source.assetFiles.get(id));
            else if(source.assets.containsKey(id))inputs.assets.put(id,source.assets.get(id));
        }
        if(ids.isEmpty()){if(!adjacent)idle.restart();return;}
        worker=new SwingWorker<>(){
            protected Void doInBackground(){
                for(String id:ids){
                    if(isCancelled())break;
                    BufferedImage image=null;
                    try{image=PublicationImport.decodeImage(inputs.openAsset(id),bound);}
                    catch(Exception ignored){ /* Keep the remaining layers usable. */ }
                    if(!isCancelled())publish(new Decoded(id,image));
                }
                return null;
            }
            protected void process(List<Decoded> batch){
                if(worker!=this||isCancelled())return;
                for(var item:batch){
                    if(item.image()!=null){
                        ready.put(item.id(),item.image());
                        resolution.put(item.id(),bound);
                    }
                }
                if(!adjacent)repaint.run();
            }
            protected void done(){
                if(worker!=this||isCancelled())return;
                worker=null;
                if(!adjacent)idle.restart();
            }
        };
        worker.execute();
    }
}

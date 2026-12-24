package gy.deckers.studio;

import javax.swing.SwingWorker;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.function.Consumer;

/** Dialog-local cache of small rendered previews only. File opens always reverify the original. */
final class TemplatePreviews<T> {
    interface Loader<T>{T load() throws Exception;}
    private record Key(Path path,int page,Object identity,long size,java.nio.file.attribute.FileTime modified){}
    private final LinkedHashMap<Key,T> cache=new LinkedHashMap<>(16,.75f,true);
    private SwingWorker<T,Void> worker;

    void cancel(){
        if(worker!=null)worker.cancel(true);
        worker=null;
    }

    private static Key key(Path file,int page)throws java.io.IOException{
        var attrs=Files.readAttributes(file,BasicFileAttributes.class);
        return new Key(file,page,attrs.fileKey(),attrs.size(),attrs.lastModifiedTime());
    }

    void request(Path file,int page,Loader<T> loader,Consumer<T> display,Runnable failure){
        cancel();
        worker=new SwingWorker<>(){
            private Key revision;
            protected T doInBackground()throws Exception{
                if(file!=null){
                    revision=key(file,page);
                    synchronized(cache){
                        var hit=cache.get(revision);
                        if(hit!=null)return hit;
                    }
                }
                // Skip intermediate selections when arrowing through a list.
                Thread.sleep(90);
                T result=loader.load();
                if(file!=null&&!isCancelled()&&!revision.equals(key(file,page)))
                    throw new java.io.IOException("Template changed during preview.");
                return result;
            }
            protected void done(){
                if(worker!=this||isCancelled())return;
                worker=null;
                try{
                    var result=get();
                    if(revision!=null)synchronized(cache){
                        cache.put(revision,result);
                        if(cache.size()>16)cache.remove(cache.keySet().iterator().next());
                    }
                    display.accept(result);
                }catch(Exception ex){failure.run();}
            }
        };
        worker.execute();
    }
}

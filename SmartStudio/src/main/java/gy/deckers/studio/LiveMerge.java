package gy.deckers.studio;

import com.google.gson.*;
import java.util.*;

/** Rebase edits made since the last acknowledged snapshot onto the room's newer state. */
final class LiveMerge {
    static Map<String,String> merge(Map<String,String> base,Map<String,String> local,Map<String,String> remote) {
        var result=new LinkedHashMap<>(remote);
        var keys=new HashSet<>(base.keySet());
        keys.addAll(local.keySet());
        for(String key:keys){
            String b=base.get(key), l=local.get(key), r=remote.get(key);
            if(Objects.equals(l,b)||Objects.equals(l,r))continue;
            if(l==null){result.remove(key);continue;}
            if(b!=null&&r!=null&&!b.equals(r)&&(key.equals("design")||key.equals("values")||key.startsWith("page."))){
                result.put(key,combine(JsonParser.parseString(b),JsonParser.parseString(l),JsonParser.parseString(r),key,0).toString());
            }else result.put(key,l);
        }
        return result;
    }

    private static JsonElement combine(JsonElement b,JsonElement l,JsonElement r,String field,int depth){
        if(Objects.equals(l,b)||Objects.equals(l,r))return r;
        if(Objects.equals(r,b)||l==null||r==null||depth>40)return l;
        if(l.isJsonObject()&&r.isJsonObject()&&(b==null||b.isJsonObject())){
            JsonObject out=new JsonObject(),base=b==null?new JsonObject():b.getAsJsonObject();
            var names=new LinkedHashSet<>(r.getAsJsonObject().keySet());
            names.addAll(l.getAsJsonObject().keySet());
            for(String name:names){
                var value=combine(base.get(name),l.getAsJsonObject().get(name),r.getAsJsonObject().get(name),
                        field.equals("values")||field.equals("stories")?"text":name,depth+1);
                if(value!=null)out.add(name,value);
            }
            return out;
        }
        if(b!=null&&b.isJsonArray()&&l.isJsonArray()&&r.isJsonArray()){
            var base=b.getAsJsonArray();var left=l.getAsJsonArray();var right=r.getAsJsonArray();
            var out=new JsonArray();
            String id=switch(field){case "elements","backElements"->"photoId";case "objects","risoPages"->"id";default->null;};
            if(id!=null){
                var bm=index(base,id);var lm=index(left,id);var rm=index(right,id);
                if(bm!=null&&lm!=null&&rm!=null){
                    var order=new LinkedHashSet<>(lm.keySet().stream().toList().equals(bm.keySet().stream().toList())?rm.keySet():lm.keySet());
                    order.addAll(rm.keySet());
                    for(String key:order){
                        if(bm.containsKey(key)&&(!lm.containsKey(key)||!rm.containsKey(key)))continue;
                        var value=combine(bm.get(key),lm.get(key),rm.get(key),field,depth+1);
                        if(value!=null)out.add(value);
                    }
                    return out;
                }
            }
            if(left.size()>=base.size()&&right.size()>=base.size()){
                for(int i=0;i<base.size();i++)out.add(combine(base.get(i),left.get(i),right.get(i),field,depth+1));
                for(int i=base.size();i<right.size();i++)out.add(right.get(i));
                for(int i=base.size();i<left.size();i++)out.add(left.get(i));
                return out;
            }
        }
        if(field.equals("text")&&string(l)&&string(r)&&(b==null||string(b)))
            return new JsonPrimitive(text(b==null?"":b.getAsString(),l.getAsString(),r.getAsString()));
        return l;
    }
    private static boolean string(JsonElement e){return e.isJsonPrimitive()&&e.getAsJsonPrimitive().isString();}
    private static Map<String,JsonElement> index(JsonArray array,String id){
        var map=new LinkedHashMap<String,JsonElement>();
        for(var item:array){
            if(!item.isJsonObject()||!item.getAsJsonObject().has(id)||map.put(item.getAsJsonObject().get(id).getAsString(),item)!=null)return null;
        }
        return map;
    }
    private record Edit(int start,int end,String replacement){}
    private static Edit edit(String base,String next){
        int i=0,j=0,n=Math.min(base.length(),next.length());
        while(i<n&&base.charAt(i)==next.charAt(i))i++;
        while(j<n-i&&base.charAt(base.length()-1-j)==next.charAt(next.length()-1-j))j++;
        return new Edit(i,base.length()-j,next.substring(i,next.length()-j));
    }
    static String text(String base,String local,String remote){
        Edit a=edit(base,remote),b=edit(base,local);
        if(b.start<a.start){var swap=a;a=b;b=swap;}
        if(a.end>b.start)return local;
        return base.substring(0,a.start)+a.replacement+base.substring(a.end,b.start)+b.replacement+base.substring(b.end);
    }
}

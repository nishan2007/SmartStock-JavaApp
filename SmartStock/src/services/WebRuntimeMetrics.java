package services;

import com.sun.net.httpserver.HttpExchange;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Aggregate counters only: no credentials, image bytes, URLs, or visitor identities. */
public final class WebRuntimeMetrics {
    private static final Map<String,WebRuntimeMetrics> ALL=new ConcurrentHashMap<>();
    private volatile long startedAt;
    private volatile Failure latest;
    private record Failure(int code,long at) {}
    private final AtomicLong requests=new AtomicLong(),errors=new AtomicLong(),bytes=new AtomicLong();
    public static void started(String id){WebStatusService.recovered(id);ALL.computeIfAbsent(id,k->new WebRuntimeMetrics()).startedAt=System.currentTimeMillis();}
    public static void record(String id,HttpExchange x){
        var metric=ALL.computeIfAbsent(id,k->new WebRuntimeMetrics());metric.requests.incrementAndGet();
        if(x.getResponseCode()>=500){
            metric.errors.incrementAndGet();
            metric.latest=new Failure(x.getResponseCode(),System.currentTimeMillis());
        }
        try{metric.bytes.addAndGet(Long.parseLong(x.getResponseHeaders().getFirst("Content-Length")));}catch(Exception ignored){}
    }
    static Map<String,Object> snapshot(String id){
        var m=ALL.get(id);
        if(m==null)return Map.of("available",false);
        var result=new java.util.LinkedHashMap<String,Object>();
        result.put("available",true);result.put("startedAt",m.startedAt);
        result.put("requests",m.requests.get());result.put("errors",m.errors.get());result.put("responseBytes",m.bytes.get());
        Failure failure=m.latest;
        if(failure!=null){result.put("lastErrorCode",failure.code());result.put("lastErrorAt",failure.at());}
        return result;
    }
}

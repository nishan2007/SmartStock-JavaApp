package services;

import data.DB;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.security.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.*;

/** Standalone, loopback-only server for test-document-https.ps1. Uses synthetic sessions. */
public final class DocumentHttpsProbe {
    private record Account(UUID device,String token,String session) {}
    private final Path root=Path.of(System.getProperty("user.home"));
    private final Map<Integer,Account> accounts=new HashMap<>();
    private String endpoint,pin;

    public static void main(String[] args)throws Exception{
        new DocumentHttpsProbe().run(Integer.parseInt(args[0]),Path.of(args[1]),Path.of(args[2]));
    }

    @SuppressWarnings("unchecked")
    private void run(int port,Path a,Path b)throws Exception{
        if(!Files.isRegularFile(root.resolve("pg/PG_VERSION"))||Files.exists(root.resolve(".smartstock")))
            throw new IllegalStateException("Use a fresh test profile");
        String jdbc="jdbc:postgresql://127.0.0.1:"+port+"/postgres";
        System.setProperty("smartstock.environment","development");
        System.setProperty("smartstock.db.mode","SERVER");
        System.setProperty("smartstock.db.url",jdbc);
        System.setProperty("smartstock.db.user","documents_probe");
        System.setProperty("smartstock.db.password",Files.readString(root.resolve("password")).strip());
        Files.delete(root.resolve("password"));
        // This disposable schema contains only the relations used by the HTTPS route.
        var ready=DB.class.getDeclaredField("ENSURED_SCHEMA_KEYS");
        ready.setAccessible(true);
        ((Set<String>)ready.get(null)).add("SERVER|"+jdbc);
        try(var connection=DB.getConnection();var sql=connection.createStatement()){
            try(var rs=sql.executeQuery("show data_directory")){
                rs.next();
                if(!Files.isSameFile(root.resolve("pg"),Path.of(rs.getString(1))))throw new AssertionError("Wrong database");
            }
            seed(sql);
            var stores=Class.forName("services.StudioPublicationTemplateStore$Production").getDeclaredField("STORES");
            stores.setAccessible(true);
            var registry=(Map<String,StudioPublicationTemplateStore>)stores.get(null);
            var backups=new java.util.concurrent.ConcurrentHashMap<String,byte[]>();
            var cloud=new StudioTemplateStore.Cloud(){
                public void upload(String id,Path file)throws Exception{backups.put(id,Files.readAllBytes(file));}
                public boolean download(String id,Path target)throws Exception{
                    if(!backups.containsKey(id))return false;
                    Files.write(target,backups.get(id));
                    return true;
                }
            };
            var library=new StudioPublicationTemplateStore(root.resolve("library"),cloud,"DOCUMENTS");
            registry.put("DOCUMENTS",library);
            var server=LanHttpsTransport.create(new InetSocketAddress("127.0.0.1",0),tls());
            var constructor=LanApiServer.class.getDeclaredConstructor(com.sun.net.httpserver.HttpsServer.class,
                LanTlsIdentity.class,LanDiscoveryService.class);
            constructor.setAccessible(true);
            var install=LanApiServer.class.getDeclaredMethod("installRoutes");
            install.setAccessible(true);
            install.invoke(constructor.newInstance(server,null,null));
            server.start();
            try{
                endpoint="https://127.0.0.1:"+server.getAddress().getPort();
                phase(a,4,"create");
                phase(b,6,"denied");
                phase(b,5,"revise");
                phase(b,5,"revoke",sql);
                phase(b,5,"denied");
                sql.execute("UPDATE devices SET allow_studio=false WHERE last_store_id=2");
                phase(b,5,"blocked");
                phase(a,4,"verify");
                library.backupPending();
                Path recovered=Files.createDirectory(root.resolve("recovered"));
                Path catalog;
                try(var files=Files.walk(root.resolve("library"))){
                    catalog=files.filter(file->file.endsWith("backup-catalog.json")).findFirst().orElseThrow();
                }
                StudioDocumentRecovery.restore(catalog,recovered.resolve("store-1"),backups::get);
                registry.put("DOCUMENTS",new StudioPublicationTemplateStore(recovered,cloud,"DOCUMENTS"));
                phase(a,4,"verify");
                phase(a,4,"restore");
                phase(a,4,"template");
                System.out.println("PASS pinned HTTPS, separate sessions, revoked store and device, stale write rejection, recovered DOCX and PDF");
            }finally{server.stop(0);}
        }
    }

    private SSLContext tls()throws Exception{
        String password=UUID.randomUUID().toString();
        Path file=root.resolve("tls.p12");
        LanTlsIdentity.generateKeyStore(file,password,"localhost");
        var keys=KeyStore.getInstance("PKCS12");
        try(var in=Files.newInputStream(file)){keys.load(in,password.toCharArray());}
        Files.delete(file);
        pin=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(keys.getCertificate(keys.aliases().nextElement()).getEncoded()));
        var km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys,password.toCharArray());
        var tls=SSLContext.getInstance("TLS");
        tls.init(km.getKeyManagers(),null,null);
        return tls;
    }

    private void seed(Statement sql)throws Exception{
        sql.execute("""
            CREATE TABLE locations(location_id int,name text);
            CREATE TABLE user_locations(user_id int,location_id int);
            CREATE TABLE users(user_id int,is_active boolean);
            CREATE TABLE devices(device_id uuid,last_store_id int,allow_studio boolean,is_blocked boolean,
                is_approved boolean,allow_persistent_login boolean,auto_logout_enabled boolean,auto_logout_minutes int);
            CREATE TABLE studio_device_clients(device_id uuid,installation_id text,location_id int,credential_hash text,credential_expires_at timestamptz);
            CREATE TABLE lan_api_sessions(session_id uuid,user_id int,device_id uuid,location_id int,session_hash text,
                expires_at timestamptz,absolute_expires_at timestamptz,revoked_at timestamptz,client_application text);
            CREATE TABLE lan_api_request_audit(request_id uuid,device_id uuid,user_id int,location_id int,method text,
                route text,operation_key text,outcome text,status_code int,source_address inet);
            INSERT INTO locations VALUES (1,'First store'),(2,'Second store');
            INSERT INTO user_locations VALUES (4,1),(5,1),(5,2),(6,2);
            """);
        for(int employee:List.of(4,5,6)){
            var user=new Account(UUID.randomUUID(),UUID.randomUUID().toString(),UUID.randomUUID().toString());
            accounts.put(employee,user);
            int store=employee==4?1:2;
            sql.execute("""
                INSERT INTO users VALUES (%1$d,true);
                INSERT INTO devices VALUES ('%2$s',%3$d,true,false,false,false,true,15);
                INSERT INTO studio_device_clients VALUES ('%2$s','%2$s',%3$d,'%4$s',now()+interval '1 hour');
                INSERT INTO lan_api_sessions VALUES (gen_random_uuid(),%1$d,'%2$s',%3$d,'%5$s',
                    now()+interval '1 hour',now()+interval '1 hour',null,'smartstudio');
                """.formatted(employee,user.device(),store,LanSecurity.sha256(user.token()),LanSecurity.sha256(user.session())));
        }
    }

    private void phase(Path image,int employee,String action)throws Exception{
        phase(image,employee,action,null);
    }

    private void phase(Path image,int employee,String action,Statement revoke)throws Exception{
        System.out.println("HTTPS "+action+" as staff "+employee);
        var user=accounts.get(employee);
        var process=new ProcessBuilder(image.resolve("runtime/bin/java.exe").toString(),"-Duser.home="+root.resolve("staff-"+employee),
            "-Dsmartstock.environment=development","-Dsmartstock.db.mode=CLIENT","-cp",
            root.resolve("classes")+";"+image.resolve("app")+"/*;"+image.resolve("app/lib")+"/*",
            "gy.deckers.studio.DocumentHandoffProbe",action,root.resolve("test-ids").toString(),"https")
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.INHERIT).start();
        try{
            try(var input=process.outputWriter()){
                input.write(String.join("\n",endpoint,pin,user.token(),user.session())+"\n");
            }
            if(revoke!=null){
                Path signal=root.resolve("test-ids/open-and-edited");
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(60);
                while(!Files.exists(signal)&&process.isAlive()&&System.nanoTime()<deadline)Thread.sleep(100);
                if(!Files.exists(signal))throw new AssertionError("Editor failed to signal an open document");
                if(revoke.executeUpdate("DELETE FROM user_locations WHERE user_id=5 AND location_id=1")!=1)
                    throw new AssertionError("Expected one store assignment to revoke");
            }
            if(!process.waitFor(120,TimeUnit.SECONDS)||process.exitValue()!=0)throw new AssertionError("Failed "+action);
        }finally{if(process.isAlive())process.destroyForcibly();}
    }
}

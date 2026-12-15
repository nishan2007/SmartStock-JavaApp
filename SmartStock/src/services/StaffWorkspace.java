package services;

import com.google.gson.*;
import java.io.*;
import java.nio.file.Files;
import java.sql.Connection;
import java.time.*;
import java.util.*;
import javax.imageio.ImageIO;
import managers.CompanyCustomizationManager;
import services.LanEmployeeAdminService.Employee;

/** Employee management inside the authenticated Deckers screen dispatcher. */
final class StaffWorkspace {
    private static final Gson JSON = LanJson.create();
    private StaffWorkspace() {}

    static Object execute(Connection c,int store,int actor,String name,JsonObject b) throws Exception {
        try {
            try { return dispatch(c,store,actor,name,b); }
            finally { if(c.getAutoCommit())c.setAutoCommit(false); }
        } catch (LanApiServer.ApiException ex) {
            throw new MobileDeviceService.Denied(400,"EMPLOYEE_CHANGE",ex.getMessage());
        } catch (IllegalArgumentException | JsonParseException ex) {
            throw new MobileDeviceService.Denied(400,"INVALID_EMPLOYEE","Check the employee details and selected files.");
        } catch (java.sql.SQLException ex) {
            throw new MobileDeviceService.Denied(409,"EMPLOYEE_SAVE","23505".equals(ex.getSQLState())
                    ?"That employee or username already exists.":"Could not complete the employee request. Refresh and check the details.");
        }
    }

    private static String text(JsonObject b,String key) {
        return b.has(key)&&!b.get(key).isJsonNull()?b.get(key).getAsString().trim():"";
    }

    private static Object dispatch(Connection c,int store,int actor,String name,JsonObject b) throws Exception {
        String action=text(b,"action");
        if(Set.of("APPLICATION","ATTACHMENT","REVIEW","APPROVE","LEGACY").contains(action)&&!b.has("registrationId"))
            throw new IllegalArgumentException();
        UUID registration=b.has("registrationId")?UUID.fromString(text(b,"registrationId")):null;
        Integer id=b.has("userId")?b.get("userId").getAsInt():null;
        switch(action) {
            case "APPLICATION":
                return EmploymentApplicationService.read(c,registration,null,true);
            case "ATTACHMENT": {
                var doc=EmploymentApplicationService.download(c,registration,null,UUID.fromString(text(b,"attachmentId")),true,new EmploymentPortalCloud());
                return file(doc.bytes(),doc.type());
            }
            case "REVIEW": {
                String status=text(b,"status"),message=text(b,"message"),note=text(b,"note");
                if(!Set.of("UNDER_REVIEW","INTERVIEW","INFORMATION_REQUESTED","REJECTED").contains(status)
                        ||message.length()>2000||note.length()>4000||status.equals("INFORMATION_REQUESTED")&&message.isEmpty())
                    throw new IllegalArgumentException();
                EmploymentApplicationService.transition(c,registration,null,status,message,note,actor);
                return Map.of("saved",true);
            }
            case "LINK": {
                String url;
                try { url=EmploymentPortalConfig.origin()+"/register"; }
                catch(IllegalStateException e){return Map.of("enabled",false);}
                try(var p=c.prepareStatement("SELECT enabled FROM employee_registration_runtime WHERE runtime_id=1");var r=p.executeQuery()){
                    return Map.of("enabled",r.next()&&r.getBoolean(1),"url",url,"qr",png(BadgePrintService.renderQrCode(url,320)));
                }
            }
            case "LEGACY": {
                var row=EmployeeRegistrationService.list(c,true).stream().filter(a->a.id().equals(registration)).findFirst().orElseThrow(IllegalArgumentException::new);
                if(row.documentUrl()==null||row.documentUrl().isBlank())throw new IllegalArgumentException();
                byte[] bytes=LanApiServer.employeeFileBytes(row.documentUrl());
                return file(bytes,type(bytes));
            }
            case "PHOTO","ORIGINAL","ORIGINAL_DISPLAY","ID": {
                if(id==null)throw new IllegalArgumentException();
                try(var p=c.prepareStatement("SELECT employee_photo_url,employee_photo_source_url,employee_id_card_document_url FROM users WHERE user_id=?")){
                    p.setInt(1,id);
                    try(var r=p.executeQuery()){
                        if(!r.next())throw new IllegalArgumentException();
                        String ref=r.getString(action.equals("ID")?3:action.equals("ORIGINAL")?2:1);
                        if(ref==null||ref.isBlank())throw new IllegalArgumentException();
                        byte[] bytes;
                        if(ImageAssetReference.isAssetReference(ref)){
                            if(!ServerImageAssetService.isEmployeePhoto(c,ref))throw new IllegalArgumentException();
                            bytes=ServerImageAssetService.load(c,ref).bytes();
                        } else bytes=LanApiServer.employeeFileBytes(ref);
                        if(action.equals("PHOTO"))return Map.of("image",png(EmployeePhotoFraming.avatar(
                                decodeImage(bytes),144,true,false)));
                        return file(bytes,type(bytes));
                    }
                }
            }
        }
        LocalDate today;
        try(var p=c.prepareStatement("SELECT timezone FROM locations WHERE location_id=?")){
            p.setInt(1,store);
            try(var r=p.executeQuery()){
                if(!r.next())throw new IllegalArgumentException();
                today=LocalDate.now(ZoneId.of(r.getString(1)));
            }
        }
        var state=LanEmployeeAdminService.state(c,id,today);
        if(action.equals("LIST")){
            Map<Integer,List<Integer>> locations=new HashMap<>();
            try(var p=c.prepareStatement("SELECT user_id,location_id FROM user_locations");var rs=p.executeQuery()){
                while(rs.next())locations.computeIfAbsent(rs.getInt(1),k->new ArrayList<>()).add(rs.getInt(2));
            }
            var rows=state.employees().stream().map(e->Map.of("userId",e.userId(),"name",e.fullName(),
                    "nickname",Objects.toString(e.nickname(),""),"username",e.username(),"active",e.active(),
                    "role",e.role(),"photo",!e.photoUrl().isBlank(),"locations",locations.getOrDefault(e.userId(),List.of()))).toList();
            var applications=EmployeeRegistrationService.list(c,true).stream().map(a->{
                JsonObject row=JSON.toJsonTree(a).getAsJsonObject();
                row.addProperty("hasDocument",!text(row,"documentUrl").isEmpty());
                row.remove("documentUrl");
                return row;
            }).toList();
            return Map.of("employees",rows,"roles",state.roles(),"stores",state.stores(),"today",today,
                    "store",store,"applications",applications);
        }
        Employee employee=id==null?null:state.employees().stream().filter(e->e.userId()==id).findFirst().orElseThrow(IllegalArgumentException::new);
        if(action.equals("CREATE")||action.equals("APPROVE")||action.equals("UPDATE")){
            if(action.equals("UPDATE")!=(id!=null))throw new IllegalArgumentException();
            var data=b.getAsJsonObject("employee");
            if(action.equals("APPROVE")&&data==null&&registration!=null){
                c.commit();
                return Map.of("userId",EmployeeRegistrationService.approve(c,registration,null,actor,name,LanApiServer.registrationCloud()));
            }
            if(data==null)throw new IllegalArgumentException();
            int passwordLength=text(data,"password").length();
            if((action.equals("CREATE")||passwordLength>0)&&passwordLength<8)throw new IllegalArgumentException();
            prepare(c,data,employee,state);
            if(action.equals("APPROVE")){
                if(registration==null)throw new IllegalArgumentException();
                c.commit();
                return Map.of("userId",EmployeeRegistrationService.approve(c,registration,JSON.fromJson(data,LanEmployeeAdminService.SaveRequest.class),
                        actor,name,LanApiServer.registrationCloud()));
            }
            return LanApiServer.employeeChange(c,actor,store,null,action,b);
        }
        if(employee==null)throw new IllegalArgumentException();
        return switch(action){
            case "DETAIL" -> {
                JsonObject row=JSON.toJsonTree(employee).getAsJsonObject();
                for(String key:List.of("photoUrl","photoSourceUrl","idCardUrl"))row.addProperty(key,!text(row,key).isEmpty());
                yield Map.of("employee",row,"stores",state.stores(),"payroll",state.payroll());
            }
            case "DEACTIVATE","ROTATE_BADGE","CLEAR_LOGIN_ATTEMPTS" ->
                    LanApiServer.employeeChange(c,actor,store,null,action,b);
            case "BADGE" -> badge(c,id,store,b);
            case "PRINTED" -> {
                BadgePrintService.incrementBadgePrintCount(c,id,store);
                yield Map.of("recorded",true);
            }
            case "ENROLL","REPLACE","REVOKE" -> {
                if(!action.equals("ENROLL"))AppleWalletBadgeService.revoke(c,id,store,actor);
                LanApiServer.auditSecurity(c,"APPLE_WALLET_"+action,null,actor,"employee_user_id="+id);
                if(action.equals("REVOKE"))yield Map.of("revoked",true);
                var link=AppleWalletBadgeService.createEnrollment(c,id,store,actor);
                yield Map.of("url",link.url(),"qr",png(BadgePrintService.renderQrCode(link.url(),320)));
            }
            default -> throw new IllegalArgumentException();
        };
    }

    private static void prepare(Connection c,JsonObject data,Employee old,LanEmployeeAdminService.State state)throws Exception{
        if(data==null||!data.has("active")||!data.get("active").isJsonPrimitive()||!data.getAsJsonPrimitive("active").isBoolean())
            throw new IllegalArgumentException();
        data.remove("supabaseAccessToken");
        data.addProperty("photoUrl",old==null?"":old.photoUrl());
        data.addProperty("photoSourceUrl",old==null?"":old.photoSourceUrl());
        data.addProperty("idCardUrl",old==null?"":old.idCardUrl());
        if(text(data,"firstName").isBlank()||text(data,"lastName").isBlank()||text(data,"username").isBlank()
                ||!state.roles().contains(text(data,"role"))||!Set.of("HOURLY","SALARY","DAILY").contains(text(data,"compensationType")))
            throw new IllegalArgumentException();
        data.addProperty("fullName",String.join(" ",text(data,"firstName"),text(data,"middleName"),text(data,"lastName")).replaceAll(" +"," "));
        var request=JSON.fromJson(data,LanEmployeeAdminService.SaveRequest.class);
        if(request.salary()==null||request.salary().signum()<0||request.hireDate()==null||request.locationIds()==null
                ||request.locationIds().isEmpty()||!state.stores().stream().map(s->s.locationId()).toList().containsAll(request.locationIds())
                ||request.payrollPeriodType()==null||request.workHourLimit()==null||request.workHourLimit().signum()<=0)
            throw new IllegalArgumentException();
        if(data.has("image")){
            byte[] bytes=Base64.getDecoder().decode(text(data,"image"));
            var frame=EmployeePhotoFraming.decode(text(data,"photoFrame"));
            var source=decodeImage(bytes);
            data.addProperty("photoSourceUrl",storePhoto(c,bytes,type(bytes)));
            data.addProperty("photoUrl",storePhoto(c,encode(EmployeePhotoFraming.render(source,frame)),"image/png"));
            data.addProperty("photoFrame",EmployeePhotoFraming.encode(frame));
        }else if(data.has("clearPhoto")){
            data.addProperty("photoSourceUrl","");data.addProperty("photoUrl","");data.addProperty("photoFrame","");
        }else data.addProperty("photoFrame",old==null?"":old.photoFrame());
        if(data.has("document")){
            byte[] bytes=Base64.getDecoder().decode(text(data,"document"));
            String mime=type(bytes);
            if(!mime.equals("application/pdf"))decodeImage(bytes);
            data.addProperty("idCardUrl",LanApiServer.registrationCloud().uploadId(UUID.randomUUID(),mime,bytes));
        }else if(data.has("clearDocument"))data.addProperty("idCardUrl","");
    }

    private static java.awt.image.BufferedImage decodeImage(byte[] bytes)throws Exception{
        try(var stream=ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))){
            var readers=ImageIO.getImageReaders(stream);
            if(!readers.hasNext())throw new IllegalArgumentException();
            var reader=readers.next();
            try{
                reader.setInput(stream);
                if((long)reader.getWidth(0)*reader.getHeight(0)>20000000)throw new IllegalArgumentException();
                return reader.read(0);
            }finally{reader.dispose();}
        }
    }
    private static String storePhoto(Connection c,byte[] bytes,String mime)throws Exception{
        if(!mime.startsWith("image/"))throw new IllegalArgumentException();
        String filename=UUID.randomUUID()+(mime.equals("image/png")?".png":".jpg");
        return ServerImageAssetService.storeUpload(c,"EMPLOYEE_PHOTO","employee files","employee photos/"+filename,
                mime,filename,"AUTHENTICATED",bytes);
    }
    private static String type(byte[] bytes){
        if(bytes.length>=5){
            if(bytes[0]==(byte)255&&bytes[1]==(byte)216)return "image/jpeg";
            if(bytes[0]==(byte)137&&bytes[1]==80)return "image/png";
            if(new String(bytes,0,5,java.nio.charset.StandardCharsets.US_ASCII).equals("%PDF-"))return "application/pdf";
        }
        throw new IllegalArgumentException();
    }
    private static Map<String,String> file(byte[] bytes,String type){
        return Map.of("base64",Base64.getEncoder().encodeToString(bytes),"contentType",type);
    }
    private static byte[] encode(java.awt.image.BufferedImage image)throws IOException{
        var out=new ByteArrayOutputStream();
        ImageIO.write(image,"png",out);
        return out.toByteArray();
    }
    private static String png(java.awt.image.BufferedImage image)throws IOException{
        return "data:image/png;base64,"+Base64.getEncoder().encodeToString(encode(image));
    }
    private static Object badge(Connection c,int id,int store,JsonObject b)throws Exception{
        var employee=BadgePrintService.loadEmployeeBadgeData(c,id,store);
        var settings=managers.ServerCompanyCustomizationRepository.loadBadgeTemplateSettings();
        String layout=settings.layoutData();
        int index=b.has("template")?b.get("template").getAsInt():CompanyCustomizationManager.activeBadgeTemplateIndex(layout);
        List<String> templates=new ArrayList<>();
        for(int i=0;i<CompanyCustomizationManager.badgeTemplateCount();i++)templates.add(CompanyCustomizationManager.badgeTemplateDisplayName(i));
        if(index<0||index>=templates.size())throw new IllegalArgumentException();
        settings=settings.withLayoutData(CompanyCustomizationManager.badgeTemplateLayout(layout,index));
        LocalDate expiry=b.has("expiry")?LocalDate.parse(text(b,"expiry")):BadgePrintService.defaultExpiryDate();
        if(b.has("side")){
            var pdf=Files.createTempFile("badge-", ".pdf");
            try{
                BadgePrintService.saveBadgePdf(pdf,employee,settings,BadgePrintService.BadgePrintSide.valueOf(text(b,"side")),expiry);
                return file(Files.readAllBytes(pdf),"application/pdf");
            }finally{Files.deleteIfExists(pdf);}
        }
        return Map.of("templates",templates,"template",index,"expiry",expiry,
                "front",png(BadgePrintService.renderFront(employee,settings)),"back",png(BadgePrintService.renderBack(employee,settings,expiry)));
    }
}

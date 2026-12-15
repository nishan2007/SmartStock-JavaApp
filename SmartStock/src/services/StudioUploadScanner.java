package services;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.*;

/** Originals stay in quarantine until both the format check and local virus scan succeed. */
final class StudioUploadScanner {
    private StudioUploadScanner(){}
    static final Set<String> EXTENSIONS=Set.of(("pdf doc docx xls xlsx ppt pptx odt ods odp rtf txt csv "+
        "jpg jpeg png heic heif webp gif bmp tif tiff svg psd ai eps cdr zip mp3 wav m4a mp4 mov webm stl 3mf").split(" "));
    private static final Set<String> OFFICE=Set.of("docx","xlsx","pptx","odt","ods","odp","3mf");
    static String extension(String filename){
        int dot=filename.lastIndexOf('.');
        if(dot<1||filename.startsWith(".")||filename.length()>180||!filename.strip().equals(filename)
            ||filename.matches("(?is).*[\\p{Cntrl}\\\\/:*?\"<>|\\u202a-\\u202e\\u2066-\\u2069].*")
            ||filename.matches("(?i)^(con|aux|prn|nul|com\\d|lpt\\d)\\..*")
            ||filename.matches("(?i).*\\.(exe|bat|js|sh|ps1|com|scr|lnk|cmd|msi|vbs|dll|jar)\\..*"))
            throw new IllegalArgumentException("Invalid document name.");
        String ext=filename.substring(dot+1).toLowerCase(Locale.ROOT);
        if(!EXTENSIONS.contains(ext))throw new IllegalArgumentException("Unsupported file type.");
        return ext;
    }
    static Path configured(){
        String value=System.getenv("SMARTSTOCK_CLAMSCAN");
        if(value==null||value.isBlank())return null;
        Path path=Path.of(value);
        return path.isAbsolute()&&Files.isRegularFile(path)&&Files.isExecutable(path)?path:null;
    }
    static boolean clean(Path scanner,Path file,String filename)throws Exception{
        if(!matches(file,filename))return false;
        if(scanner==null)throw new IOException("Configure the document scanner.");
        var process=new ProcessBuilder(scanner.toString(),"--no-summary","--stdout","--alert-exceeds-max=yes",
            "--alert-encrypted=yes","--alert-macros=yes","--max-filesize=2000000000","--max-scansize=4000000000",
            "--max-scantime=600000","--fail-if-cvd-older-than=7",file.toAbsolutePath().toString())
            .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try{
            if(!process.waitFor(12,TimeUnit.MINUTES))throw new IOException("Document scan timed out.");
            if(process.exitValue()==1)return false;
            String output=new String(process.getInputStream().readNBytes(4096),StandardCharsets.UTF_8).strip();
            if(process.exitValue()!=0||!output.endsWith(": OK"))throw new IOException("The scanner did not confirm this file.");
            return true;
        }finally{if(process.isAlive())process.destroyForcibly();}
    }
    static boolean matches(Path file,String name)throws IOException{
        String ext=extension(name);
        byte[] bytes;
        try(var in=Files.newInputStream(file)){bytes=in.readNBytes(8192);}
        String head=new String(bytes,StandardCharsets.ISO_8859_1);
        if(head.isEmpty()||head.startsWith("MZ")||head.startsWith("\177ELF")||head.startsWith("#!"))return false;
        if(OFFICE.contains(ext)||ext.equals("zip"))return head.startsWith("PK\003\004")&&safeZip(file,ext);
        return switch(ext){
            case "doc","xls","ppt" -> head.startsWith("\320\317\021\340\241\261\032\341");
            case "jpg","jpeg" -> head.startsWith("\377\330\377");
            case "png" -> head.startsWith("\211PNG\r\n\032\n");
            case "bmp" -> head.startsWith("BM");
            case "gif" -> head.startsWith("GIF87a")||head.startsWith("GIF89a");
            case "tif","tiff" -> head.startsWith("II*\0")||head.startsWith("MM\0*");
            case "psd" -> head.startsWith("8BPS");
            case "pdf" -> head.startsWith("%PDF-");
            case "ai" -> head.startsWith("%PDF-")||head.startsWith("%!PS");
            case "eps" -> head.startsWith("%!PS")||head.startsWith("\305\320\323\306");
            case "rtf" -> head.startsWith("{\\rtf");
            case "txt","csv" -> !head.contains("\0")&&!head.stripLeading().startsWith("<");
            case "webp" -> head.startsWith("RIFF")&&head.startsWith("WEBP",8);
            case "cdr" -> head.startsWith("RIFF")&&head.startsWith("CDR",8)||head.startsWith("PK\003\004")&&safeZip(file,"cdr");
            case "wav" -> head.startsWith("RIFF")&&head.startsWith("WAVE",8);
            case "mp3" -> head.startsWith("ID3")||bytes.length>1&&bytes[0]==-1&&(bytes[1]&0xe0)==0xe0;
            case "heic","heif","mp4","mov","m4a" -> head.startsWith("ftyp",4);
            case "webm" -> head.startsWith("\032\105\337\243");
            case "svg" -> safeSvg(file);
            case "stl" -> head.stripLeading().startsWith("solid")||bytes.length>=84&&
                84L+50L*Integer.toUnsignedLong(java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(80))==Files.size(file);
            default -> false;
        };
    }
    private static boolean safeSvg(Path file)throws IOException{
        if(Files.size(file)>16_000_000)return false;
        try(var stream=Files.newInputStream(file)){
            var factory=javax.xml.stream.XMLInputFactory.newFactory();
            factory.setProperty(javax.xml.stream.XMLInputFactory.SUPPORT_DTD,false);
            factory.setProperty(javax.xml.stream.XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES,false);
            var xml=factory.createXMLStreamReader(stream);
            boolean root=false;
            try{
                while(xml.hasNext()){
                    int event=xml.next();
                    if(event==xml.DTD||event==xml.PROCESSING_INSTRUCTION||event==xml.ENTITY_REFERENCE)return false;
                    if(event==xml.START_ELEMENT){
                        String tag=xml.getLocalName().toLowerCase(Locale.ROOT);
                        if(!root&&!tag.equals("svg"))return false;
                        root=true;
                        if(Set.of("script","foreignobject","iframe","object","embed","animate","set","style").contains(tag))return false;
                        for(int i=0;i<xml.getAttributeCount();i++){
                            String attr=xml.getAttributeLocalName(i).toLowerCase(Locale.ROOT),value=xml.getAttributeValue(i).strip().toLowerCase(Locale.ROOT);
                            if(attr.startsWith("on")||attr.equals("href")&&!value.startsWith("#")||value.contains("javascript:")
                                ||value.contains("url(")&&!value.matches("url\\(#[\\w-]+\\)"))return false;
                        }
                    }
                }
                return root;
            }finally{xml.close();}
        }catch(javax.xml.stream.XMLStreamException e){return false;}
    }
    private static boolean safeZip(Path file,String ext)throws IOException{
        try(var archive=new ZipFile(file.toFile())){
            if(archive.size()>10000||archive.size()==0)return false;
            long expanded=0;
            var entries=archive.entries();
            while(entries.hasMoreElements()){
                var entry=entries.nextElement();
                String path=entry.getName().replace('\\','/').toLowerCase(Locale.ROOT);
                if(path.startsWith("/")||path.contains(":")||path.contains("../")||path.contains("vbaproject.bin")
                    ||entry.getSize()<0||entry.getSize()>2_000_000_000L||(expanded+=entry.getSize())>3_000_000_000L
                    ||path.matches(".*\\.(exe|com|msi|scr|cmd|bat|sh|ps1|js|vbs|dll|jar|lnk|url|hta|html?|zip|rar|7z|iso|dmg|app|docm|xlsm|pptm)$"))return false;
                if(ext.equals("zip")&&!entry.isDirectory()){
                    String leaf=path.substring(path.lastIndexOf('/')+1);
                    try{extension(leaf);}catch(IllegalArgumentException unsupported){return false;}
                }
            }
            return switch(ext){
                case "docx" -> archive.getEntry("word/document.xml")!=null;
                case "pptx" -> archive.getEntry("ppt/presentation.xml")!=null;
                case "xlsx" -> archive.getEntry("xl/workbook.xml")!=null;
                case "odt","odp","ods" -> archive.getEntry("content.xml")!=null;
                case "3mf" -> archive.stream().anyMatch(e->e.getName().toLowerCase(Locale.ROOT).endsWith(".model"));
                default -> true;
            };
        }catch(ZipException|IllegalArgumentException unsafe){return false;}
    }
}

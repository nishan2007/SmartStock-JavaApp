package gy.deckers.studio;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;

/** Small editable WordprocessingML fixture with structures at risk during format conversion. */
class WordReviewTest {
    private static final String W="http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String R="http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static byte[] fixture()throws Exception{
        Map<String,String> parts=new LinkedHashMap<>();
        parts.put("[Content_Types].xml","""
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
              <Override PartName="/word/header1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml"/>
              <Override PartName="/word/comments.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.comments+xml"/>
            </Types>""");
        parts.put("_rels/.rels","""
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Target="word/document.xml" Type="%s/officeDocument"/>
            </Relationships>""".formatted(R));
        parts.put("word/_rels/document.xml.rels","""
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Target="header1.xml" Type="%1$s/header"/>
              <Relationship Id="rId2" Target="comments.xml" Type="%1$s/comments"/>
            </Relationships>""".formatted(R));
        parts.put("word/header1.xml","""
            <w:hdr xmlns:w="%s"><w:p><w:r><w:t>Letterhead</w:t></w:r>
              <w:fldSimple w:instr=" PAGE "><w:r><w:t>1</w:t></w:r></w:fldSimple>
            </w:p></w:hdr>""".formatted(W));
        parts.put("word/comments.xml","""
            <w:comments xmlns:w="%s"><w:comment w:id="0" w:author="Reviewer">
              <w:p><w:r><w:t>Check details</w:t></w:r></w:p></w:comment></w:comments>""".formatted(W));
        parts.put("word/document.xml","""
            <w:document xmlns:w="%s" xmlns:r="%s" xmlns:v="urn:schemas-microsoft-com:vml"><w:body>
              <w:p><w:r><w:t>Greeting</w:t></w:r></w:p>
              <w:p><w:commentRangeStart w:id="0"/><w:r><w:t>Amount</w:t></w:r><w:commentRangeEnd w:id="0"/>
                <w:r><w:commentReference w:id="0"/></w:r>
                <w:ins w:author="Writer" w:id="1" w:date="2026-01-02T12:00:00Z"><w:r><w:t>Added</w:t></w:r></w:ins>
                <w:del w:author="Writer" w:id="2" w:date="2026-01-02T12:00:00Z"><w:r><w:delText>Removed</w:delText></w:r></w:del>
              </w:p>
              <w:p><w:r><w:pict><v:rect id="Note" style="width:120pt;height:40pt">
                <v:textbox><w:txbxContent><w:p><w:r><w:t>Inside box</w:t></w:r></w:p></w:txbxContent></v:textbox>
              </v:rect></w:pict></w:r></w:p>
              <w:sectPr><w:headerReference w:type="default" r:id="rId1"/></w:sectPr>
            </w:body></w:document>""".formatted(W,R));
        var bytes=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(bytes)){
            for(var part:parts.entrySet()){
                zip.putNextEntry(new ZipEntry(part.getKey()));
                zip.write(part.getValue().getBytes(UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    @Test void editedCopyPreservesReviewAndLayoutStructures()throws Exception{
        assumeTrue(Files.exists(WordEngine.runtime().resolve("python.exe")));
        byte[] edited;
        try(var writer=new WordEngine(fixture(),false,events->{})){
            writer.request("key","args","New text".chars().mapToObj(c->new int[]{c,0}).toList());
            edited=writer.request("docx").data();
        }
        var parts=new HashMap<String,String>();
        try(var zip=new ZipInputStream(new ByteArrayInputStream(edited))){
            for(ZipEntry e;(e=zip.getNextEntry())!=null;)parts.put(e.getName(),new String(zip.readAllBytes(),UTF_8));
        }
        String body=parts.get("word/document.xml");
        String header=parts.entrySet().stream().filter(e->e.getKey().matches("word/header[0-9]+[.]xml"))
                .map(Map.Entry::getValue).collect(java.util.stream.Collectors.joining());
        String comments=parts.getOrDefault("word/comments.xml","");
        assertAll(
            ()->assertTrue(body.contains("New text"),"Edit"),
            ()->assertTrue(header.contains("Letterhead")&&header.contains("PAGE"),()->"Header and field "+header),
            ()->assertTrue(comments.contains("Check details")&&body.contains("w:commentReference"),"Comment"),
            ()->assertTrue(body.contains("<w:ins ")&&body.contains("Added"),"Tracked insertion"),
            ()->assertTrue(body.contains("<w:del ")&&body.contains("Removed"),"Tracked deletion"),
            ()->assertTrue(body.contains("w:txbxContent")&&body.contains("Inside box"),"Text box"));
    }
}

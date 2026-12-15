package services;

import java.io.*;
import java.util.*;
import java.util.zip.*;
import javax.xml.stream.*;

/** Check shared Word files before committing them. No extraction or external XML resolution. */
final class StudioWordPackage {
    private static final int MAX_EXPANDED = 192 * 1024 * 1024;
    private static final String WORD = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private StudioWordPackage() {}

    static void validate(byte[] bytes) {
        Set<String> parts = new HashSet<>();
        XMLInputFactory xml = XMLInputFactory.newDefaultFactory();
        xml.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        xml.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        int remaining = MAX_EXPANDED;
        boolean document = false, contentType = false;
        try (ZipInputStream archive = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            byte[] buffer = new byte[16384];
            for (ZipEntry entry; (entry = archive.getNextEntry()) != null;) {
                String part = entry.getName().toLowerCase(Locale.ROOT);
                if (part.startsWith("/") || part.contains("\\") || part.contains("../") ||
                        part.contains("vbaproject") || part.contains("activex/") || part.contains("embeddings/") ||
                        !parts.add(part) || parts.size() > 5000) throw invalid();
                boolean inspect = part.endsWith(".rels") || part.endsWith(".xml");
                ByteArrayOutputStream data = inspect ? new ByteArrayOutputStream() : null;
                for (int n; (n = archive.read(buffer)) != -1;) {
                    remaining -= n;
                    if (remaining < 0) throw invalid();
                    if (inspect) data.write(buffer, 0, n);
                }
                if (!inspect) continue;
                XMLStreamReader reader = xml.createXMLStreamReader(new ByteArrayInputStream(data.toByteArray()));
                try {
                    int depth = 0;
                    while (reader.hasNext()) {
                        int event = reader.next();
                        if (event == XMLStreamConstants.DTD) throw invalid();
                        if (event == XMLStreamConstants.END_ELEMENT) depth--;
                        if (event != XMLStreamConstants.START_ELEMENT) continue;
                        if (++depth > 256) throw invalid();
                        String name = reader.getLocalName();
                        if (part.equals("word/document.xml") && depth == 1 && name.equals("document") &&
                                WORD.equals(reader.getNamespaceURI())) document = true;
                        if (part.equals("[content_types].xml")) {
                            String type = reader.getAttributeValue(null, "ContentType");
                            if (type != null && type.toLowerCase(Locale.ROOT).contains("macroenabled")) throw invalid();
                            if ("/word/document.xml".equals(reader.getAttributeValue(null, "PartName")) &&
                                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml".equals(type))
                                contentType = true;
                        }
                        if (part.endsWith(".rels") && "External".equalsIgnoreCase(reader.getAttributeValue(null, "TargetMode"))) {
                            String type = reader.getAttributeValue(null, "Type");
                            if (type == null || !type.endsWith("/hyperlink")) throw invalid();
                        }
                    }
                } finally {
                    reader.close();
                }
            }
        } catch (IOException | XMLStreamException ex) {
            throw invalid();
        }
        if (!document || !contentType || !parts.contains("_rels/.rels")) throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Choose a valid DOCX without macros, linked resources or embedded objects.");
    }
}

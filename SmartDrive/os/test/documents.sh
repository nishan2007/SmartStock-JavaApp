#!/bin/bash
# Create minimal Open XML fixtures locally. No staff documents are read.
set -euo pipefail
for kind in docx pptx xlsx; do
    mkdir -p "$kind"/{_rels,word,ppt/_rels,ppt/slides}
    (
        cd "$kind"
        if [[ $kind == docx ]]; then
            part=word/document.xml
            mime=wordprocessingml.document
            cat > "$part" <<'XML'
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
<w:body><w:p><w:r><w:t>Sample document</w:t></w:r></w:p></w:body></w:document>
XML
        elif [[ $kind == xlsx ]]; then
            part=xl/workbook.xml
            mime=spreadsheetml.sheet
            mkdir -p xl/_rels xl/worksheets
            cat > "$part" <<'XML'
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
<sheets><sheet name="Sample" sheetId="1" r:id="rId1"/></sheets></workbook>
XML
            cat > xl/_rels/workbook.xml.rels <<'XML'
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>
XML
            cat > xl/worksheets/sheet1.xml <<'XML'
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
<cols><col min="1" max="1" width="32" customWidth="1"/></cols>
<sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>Sample spreadsheet</t></is></c></row></sheetData></worksheet>
XML
        else
            part=ppt/presentation.xml
            mime=presentationml.presentation
            cat > "$part" <<'XML'
<p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
<p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
<p:sldSz cx="9144000" cy="6858000"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>
XML
            cat > ppt/_rels/presentation.xml.rels <<'XML'
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/></Relationships>
XML
            cat > ppt/slides/slide1.xml <<'XML'
<p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
<p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>
<p:sp><p:nvSpPr><p:cNvPr id="2" name="Text"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr>
<p:spPr><a:xfrm><a:off x="300000" y="300000"/><a:ext cx="6000000" cy="1500000"/></a:xfrm>
<a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr><p:txBody><a:bodyPr/><a:lstStyle/>
<a:p><a:r><a:rPr sz="2400"/><a:t>Sample presentation</a:t></a:r></a:p></p:txBody></p:sp>
</p:spTree></p:cSld></p:sld>
XML
        fi
        cat > _rels/.rels <<XML
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="$part"/></Relationships>
XML
        cat > '[Content_Types].xml' <<XML
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/$part" ContentType="application/vnd.openxmlformats-officedocument.$mime.main+xml"/>
<Override PartName="/ppt/slides/slide1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>
<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
</Types>
XML
        zip -q -r "../sample.$kind" .
    )
done

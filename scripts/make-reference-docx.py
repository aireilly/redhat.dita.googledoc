#!/usr/bin/env python3
"""Builds the reference.docx that sets the Word styles pandoc uses for the Google Doc.

Run it after changing a style here, then commit the result:

    scripts/make-reference-docx.py

It starts from pandoc's own reference.docx and patches styles.xml and the theme fonts.
"""
import pathlib
import re
import subprocess
import zipfile

OUT = pathlib.Path(__file__).resolve().parent.parent / "src/main/resources/org/dita/googledoc/reference.docx"

FONT = "Arial"
CODE_FONT = "Roboto Mono"

NEW_STYLES = f"""
  <w:style w:type="paragraph" w:customStyle="1" w:styleId="SourceCode">
    <w:name w:val="Source Code"/>
    <w:basedOn w:val="Normal"/>
    <w:link w:val="VerbatimChar"/>
    <w:pPr>
      <w:pBdr>
        <w:top w:val="single" w:sz="4" w:space="4" w:color="DDDDDD"/>
        <w:left w:val="single" w:sz="4" w:space="4" w:color="DDDDDD"/>
        <w:bottom w:val="single" w:sz="4" w:space="4" w:color="DDDDDD"/>
        <w:right w:val="single" w:sz="4" w:space="4" w:color="DDDDDD"/>
      </w:pBdr>
      <w:shd w:val="clear" w:color="auto" w:fill="F3F3F3"/>
      <w:spacing w:before="120" w:after="120" w:line="240" w:lineRule="auto"/>
    </w:pPr>
    <w:rPr>
      <w:rFonts w:ascii="{CODE_FONT}" w:hAnsi="{CODE_FONT}" w:cs="{CODE_FONT}"/>
      <w:sz w:val="20"/>
    </w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:customStyle="1" w:styleId="DraftComment">
    <w:name w:val="Draft Comment"/>
    <w:basedOn w:val="BodyText"/>
    <w:pPr>
      <w:shd w:val="clear" w:color="auto" w:fill="FFF299"/>
    </w:pPr>
    <w:rPr>
      <w:i/>
    </w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:customStyle="1" w:styleId="Note">
    <w:name w:val="Note"/>
    <w:basedOn w:val="BodyText"/>
    <w:pPr>
      <w:pBdr>
        <w:left w:val="single" w:sz="24" w:space="8" w:color="7FA7D9"/>
      </w:pBdr>
      <w:shd w:val="clear" w:color="auto" w:fill="EEF3FA"/>
      <w:ind w:left="200"/>
    </w:pPr>
  </w:style>
  <w:style w:type="paragraph" w:customStyle="1" w:styleId="NoteGap">
    <w:name w:val="Note Gap"/>
    <w:basedOn w:val="Normal"/>
    <w:pPr>
      <w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="auto"/>
    </w:pPr>
    <w:rPr>
      <w:sz w:val="2"/>
      <w:szCs w:val="2"/>
    </w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:customStyle="1" w:styleId="BuildInfo">
    <w:name w:val="Build Info"/>
    <w:basedOn w:val="Normal"/>
    <w:pPr>
      <w:pBdr>
        <w:left w:val="single" w:sz="24" w:space="8" w:color="BBBBBB"/>
      </w:pBdr>
      <w:shd w:val="clear" w:color="auto" w:fill="F5F5F5"/>
      <w:spacing w:before="0" w:after="0"/>
      <w:ind w:left="200"/>
    </w:pPr>
    <w:rPr>
      <w:color w:val="555555"/>
      <w:sz w:val="18"/>
    </w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:customStyle="1" w:styleId="SourceLink">
    <w:name w:val="Source Link"/>
    <w:basedOn w:val="Normal"/>
    <w:pPr>
      <w:spacing w:before="0" w:after="120"/>
    </w:pPr>
    <w:rPr>
      <w:color w:val="777777"/>
      <w:sz w:val="16"/>
    </w:rPr>
  </w:style>
"""

TABLE_BORDERS = """<w:tblBorders>
        <w:top w:val="single" w:sz="4" w:space="0" w:color="BBBBBB"/>
        <w:left w:val="single" w:sz="4" w:space="0" w:color="BBBBBB"/>
        <w:bottom w:val="single" w:sz="4" w:space="0" w:color="BBBBBB"/>
        <w:right w:val="single" w:sz="4" w:space="0" w:color="BBBBBB"/>
        <w:insideH w:val="single" w:sz="4" w:space="0" w:color="BBBBBB"/>
        <w:insideV w:val="single" w:sz="4" w:space="0" w:color="BBBBBB"/>
      </w:tblBorders>
      """


def sub_once(pattern, repl, text, flags=re.S):
    result, count = re.subn(pattern, repl, text, count=1, flags=flags)
    if count != 1:
        raise SystemExit(f"pattern not found: {pattern}")
    return result


def patch_styles(xml):
    # 11 pt body text, like a new Google Doc.
    xml = sub_once(r'(<w:rPrDefault>.*?<w:sz w:val=")24(" />\s*<w:szCs w:val=")24', r"\g<1>22\g<2>22", xml)
    # Inline code.
    xml = sub_once(r'(w:styleId="VerbatimChar">.*?<w:rFonts )w:ascii="Consolas" w:hAnsi="Consolas"',
                   rf'\1w:ascii="{CODE_FONT}" w:hAnsi="{CODE_FONT}"', xml)
    xml = sub_once(r'(w:styleId="VerbatimChar">.*?<w:sz w:val=")22', r"\g<1>20", xml)
    # Indent definition list descriptions under their bold term.
    xml = sub_once(r'(w:styleId="Definition">\s*<w:name w:val="Definition" />\s*<w:basedOn w:val="Normal" />)',
                   r'\1\n    <w:pPr><w:spacing w:after="120"/><w:ind w:left="720"/></w:pPr>', xml)
    # Table grid lines.
    xml = sub_once(r'(w:styleId="Table">.*?<w:tblPr>\s*)', r"\1" + TABLE_BORDERS, xml)
    return xml.replace("</w:styles>", NEW_STYLES + "</w:styles>")


def main():
    default = subprocess.run(["pandoc", "--print-default-data-file", "reference.docx"],
                             check=True, capture_output=True).stdout
    tmp = OUT.with_suffix(".tmp")
    tmp.write_bytes(default)
    OUT.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(tmp) as src, zipfile.ZipFile(OUT, "w", zipfile.ZIP_DEFLATED) as dst:
        for item in src.infolist():
            data = src.read(item.filename)
            if item.filename == "word/styles.xml":
                data = patch_styles(data.decode()).encode()
            elif item.filename == "word/theme/theme1.xml":
                data = re.sub(rb'<a:latin typeface="[^"]*"', f'<a:latin typeface="{FONT}"'.encode(), data)
            dst.writestr(item, data)
    tmp.unlink()
    print(f"Wrote {OUT}")


if __name__ == "__main__":
    main()

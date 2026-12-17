package org.dita.googledoc;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class DocxConverterTest {

    @Test
    void referenceDocx_definesThePluginStyles() throws IOException {
        String styles = readEntry(copyReference(), "word/styles.xml");
        for (String style : new String[] {"Source Code", "Verbatim Char",
                HtmlDocumentBuilder.DRAFT_STYLE, HtmlDocumentBuilder.NOTE_STYLE}) {
            assertTrue(styles.contains("w:val=\"" + style + "\""), style);
        }
        assertTrue(styles.contains("Roboto Mono"));
    }

    @Test
    void convert_reportsMissingPandoc(@TempDir Path dir) throws IOException {
        Path html = Files.writeString(dir.resolve("in.html"), "<p>x</p>");
        IOException e = assertThrows(IOException.class,
            () -> DocxConverter.convert(dir.resolve("no-pandoc").toString(), html, dir.resolve("out.docx")));
        assertTrue(e.getMessage().contains("googledoc.pandoc"));
    }

    @Test
    void convert_appliesCustomStyles(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue(pandocInstalled(), "pandoc is not installed");
        Path html = Files.writeString(dir.resolve("in.html"), """
            <html><body><h1 id="t">T</h1>
            <div data-custom-style="Draft Comment"><p>Draft comment: check</p></div>
            <ol><li><p>Step</p><pre><code>oc get pods</code></pre></li></ol>
            </body></html>""");
        Path docx = dir.resolve("out.docx");

        DocxConverter.convert("pandoc", html, docx);

        String document = readEntry(docx, "word/document.xml");
        assertTrue(document.contains("w:val=\"DraftComment\""));
        assertTrue(document.contains("w:val=\"SourceCode\""));
        assertTrue(document.contains("w:numPr"), "the step stays a numbered list item");
    }

    private static Path copyReference() throws IOException {
        Path tmp = Files.createTempFile("reference", ".docx");
        try (var in = DocxConverter.class.getResourceAsStream(DocxConverter.REFERENCE_DOCX)) {
            assertNotNull(in);
            Files.copy(in, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        return tmp;
    }

    private static String readEntry(Path zip, String name) throws IOException {
        try (ZipFile file = new ZipFile(zip.toFile())) {
            return new String(file.getInputStream(file.getEntry(name)).readAllBytes(),
                StandardCharsets.UTF_8);
        }
    }

    private static boolean pandocInstalled() {
        try {
            return new ProcessBuilder("pandoc", "--version").start().waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}

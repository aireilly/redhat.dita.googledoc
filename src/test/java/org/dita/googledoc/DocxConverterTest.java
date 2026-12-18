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
                HtmlDocumentBuilder.DRAFT_STYLE, HtmlDocumentBuilder.NOTE_STYLE,
                HtmlDocumentBuilder.NOTE_GAP_STYLE,
                HtmlDocumentBuilder.BUILD_INFO_STYLE, HtmlDocumentBuilder.SOURCE_STYLE}) {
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

    @Test
    void command_picksTheHighlightingOptionForThePandocVersion() {
        Path p = Path.of("x");
        assertTrue(DocxConverter.command("pandoc", p, p, p, "tango", true)
            .contains("--syntax-highlighting=tango"));
        assertTrue(DocxConverter.command("pandoc", p, p, p, "none", true)
            .contains("--syntax-highlighting=none"));
        assertTrue(DocxConverter.command("pandoc", p, p, p, "", false)
            .contains("--highlight-style=pygments"));
        assertTrue(DocxConverter.command("pandoc", p, p, p, "none", false).contains("--no-highlight"));
    }

    @Test
    void supportsSyntaxHighlighting_fromVersion38() {
        assertTrue(DocxConverter.supportsSyntaxHighlighting("pandoc 3.8\nFeatures: +server"));
        assertTrue(DocxConverter.supportsSyntaxHighlighting("pandoc 3.10.1"));
        assertTrue(DocxConverter.supportsSyntaxHighlighting("pandoc.exe 4.0"));
        assertFalse(DocxConverter.supportsSyntaxHighlighting("pandoc 3.7.0.2"));
        assertFalse(DocxConverter.supportsSyntaxHighlighting("pandoc 2.19.2"));
        assertFalse(DocxConverter.supportsSyntaxHighlighting("not pandoc"));
    }

    @Test
    void convert_colorsCodeWithALanguage(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue(pandocInstalled(), "pandoc is not installed");
        Path html = Files.writeString(dir.resolve("in.html"), """
            <html><body><pre class="yaml"><code>kind: Pod # a pod</code></pre></body></html>""");

        Path colored = dir.resolve("colored.docx");
        DocxConverter.convert("pandoc", html, colored);
        String document = readEntry(colored, "word/document.xml");
        assertTrue(document.contains("w:val=\"CommentTok\""), document);
        assertTrue(document.contains("w:val=\"SourceCode\""), "still in the grey code box");

        Path plain = dir.resolve("plain.docx");
        DocxConverter.convert("pandoc", html, plain, "none");
        assertFalse(readEntry(plain, "word/document.xml").contains("Tok\""));
    }

    @Test
    void convert_writesWordComments(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue(pandocInstalled(), "pandoc is not installed");
        Path html = Files.writeString(dir.resolve("in.html"), """
            <html><body><p><span class="comment-start" id="1" author="jdoe"
            date="2026-12-01T00:00:00Z">Is this right?</span>Run it.<span class="comment-end"
            id="1"></span></p></body></html>""");
        Path docx = dir.resolve("out.docx");

        DocxConverter.convert("pandoc", html, docx);

        String comments = readEntry(docx, "word/comments.xml");
        assertTrue(comments.contains("w:author=\"jdoe\""), comments);
        assertTrue(comments.contains("w:date=\"2026-12-01T00:00:00Z\""));
        assertTrue(comments.contains("Is this right?"));
        String document = readEntry(docx, "word/document.xml");
        assertTrue(document.contains("commentRangeStart w:id=\"1\""));
        assertTrue(document.contains("commentRangeEnd w:id=\"1\""));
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

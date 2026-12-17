package org.dita.googledoc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GoogleDocRendererTest {

    private static void write(Path file, String content) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static void job(Path temp, String input, Path out) throws Exception {
        write(temp.resolve(".job.xml"), """
            <?xml version="1.0" ?><job>
            <property name="user.input.file"><string>%s</string></property>
            <property name="outputdir"><string>%s</string></property>
            </job>""".formatted(input, out));
    }

    @Test
    void readJob_readsInputAndOutput(@TempDir Path dir) throws Exception {
        Path temp = dir.resolve("temp");
        job(temp, "guides/guide.ditamap", dir.resolve("out"));
        GoogleDocRenderer.Job job = GoogleDocRenderer.readJob(temp);
        assertEquals("guides/guide.ditamap", job.inputFile());
        assertEquals(dir.resolve("out"), job.outputDir());
    }

    @Test
    void collectParts_followsMapOrderDepthAndChunks(@TempDir Path dir) throws Exception {
        Path temp = dir.resolve("temp");
        Path out = dir.resolve("out");
        job(temp, "guides/guide.ditamap", out);
        write(temp.resolve("guides/guide.ditamap"), """
            <map><title>Guide</title>
              <topicref href="intro.dita">
                <topicref href="../shared/details.dita"/>
                <topicref href="intro.dita#intro/chunked"/>
              </topicref>
              <frontmatter><preface href="intro.dita"><topicmeta><navtitle>Intro</navtitle></topicmeta></preface></frontmatter>
              <topichead><topicmeta><navtitle>Reference</navtitle></topicmeta>
                <topicref href="ref.dita"/>
              </topichead>
              <topicref href="notes.pdf" format="pdf"/>
              <topicref href="https://example.com" scope="external"/>
              <topicref href="missing.dita"/>
            </map>""");
        for (String page : List.of("guides/intro.html", "shared/details.html", "guides/ref.html")) {
            write(out.resolve(page), "<html></html>");
        }

        var parts = GoogleDocRenderer.collectParts(temp, GoogleDocRenderer.readJob(temp));

        assertEquals(List.of(
            new HtmlDocumentBuilder.Page(out.resolve("guides/intro.html"), 0),
            new HtmlDocumentBuilder.Page(out.resolve("shared/details.html"), 1),
            new HtmlDocumentBuilder.Heading("Reference", 0),
            new HtmlDocumentBuilder.Page(out.resolve("guides/ref.html"), 1)), parts);
    }

    @Test
    void collectParts_topicInputIsItsOwnPage(@TempDir Path dir) throws Exception {
        Path temp = dir.resolve("temp");
        Path out = dir.resolve("out");
        job(temp, "topics/task.dita", out);
        write(temp.resolve("topics/task.dita"), "<task id=\"t\"><title>Do it</title></task>");
        write(out.resolve("topics/task.html"), "<html></html>");

        var parts = GoogleDocRenderer.collectParts(temp, GoogleDocRenderer.readJob(temp));

        assertEquals(List.of(new HtmlDocumentBuilder.Page(out.resolve("topics/task.html"), 0)), parts);
        assertEquals("Do it", GoogleDocRenderer.parseTitle(temp.resolve("topics/task.dita")));
    }

    @Test
    void parseTitle_prefersMainbooktitle() throws Exception {
        Path bookmap = Path.of(getClass().getResource("/sample/sample-bookmap.ditamap").toURI());
        assertEquals("Sample Bookmap", GoogleDocRenderer.parseTitle(bookmap));
    }

    @Test
    void isMap_distinguishesMapsFromTopics() throws Exception {
        Path dir = Path.of(getClass().getResource("/sample/sample.ditamap").toURI()).getParent();
        assertTrue(GoogleDocRenderer.isMap(dir.resolve("sample.ditamap")));
        assertTrue(GoogleDocRenderer.isMap(dir.resolve("sample-bookmap.ditamap")));
        assertFalse(GoogleDocRenderer.isMap(dir.resolve("intro.dita")));
    }
}

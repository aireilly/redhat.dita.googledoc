package org.dita.googledoc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    private static void jobWithFiles(Path temp, String input, Path out, Path src) throws Exception {
        write(temp.resolve(".job.xml"), """
            <?xml version="1.0" ?><job>
            <property name="user.input.file"><string>%s</string></property>
            <property name="outputdir"><string>%s</string></property>
            <files>
            <file src="%s" uri="guides/guide.ditamap" format="ditamap"/>
            <file src="%s" uri="guides/intro.dita" format="dita"/>
            <file src="%s" uri="shared/my%%20details.dita" format="dita"/>
            <file src="https://example.com/x.dita" uri="x.dita" format="dita"/>
            </files></job>""".formatted(input, out,
                src.resolve("docs/guides/guide.ditamap").toUri(),
                src.resolve("docs/guides/intro.dita").toUri(),
                src.resolve("docs/shared/my details.dita").toUri()));
    }

    @Test
    void readJob_mapsTempFilesToTheirSources(@TempDir Path dir) throws Exception {
        Path temp = dir.resolve("temp");
        Path src = dir.resolve("src");
        jobWithFiles(temp, "guides/guide.ditamap", dir.resolve("out"), src);

        GoogleDocRenderer.Job job = GoogleDocRenderer.readJob(temp);

        assertEquals(src.resolve("docs/guides/intro.dita"),
            job.sourceOf(temp, temp.resolve("guides/intro.dita")));
        assertEquals(src.resolve("docs/shared/my details.dita"),
            job.sourceOf(temp, temp.resolve("shared/my details.dita")));
        assertNull(job.sourceOf(temp, temp.resolve("x.dita")), "only local files have a source");
    }

    @Test
    void collectParts_carriesTheSourceFile(@TempDir Path dir) throws Exception {
        Path temp = dir.resolve("temp");
        Path out = dir.resolve("out");
        Path src = dir.resolve("src");
        jobWithFiles(temp, "guides/guide.ditamap", out, src);
        write(temp.resolve("guides/guide.ditamap"), "<map><topicref href=\"intro.dita\"/></map>");
        write(out.resolve("guides/intro.html"), "<html></html>");

        var parts = GoogleDocRenderer.collectParts(temp, GoogleDocRenderer.readJob(temp));

        assertEquals(List.of(new HtmlDocumentBuilder.Page(out.resolve("guides/intro.html"), 0,
            src.resolve("docs/guides/intro.dita"))), parts);
    }

    @Test
    void banner_listsInputCommitFilterAndTime(@TempDir Path dir) throws Exception {
        Path root = Files.createDirectories(dir.resolve("repo")).toRealPath();
        Path map = Files.writeString(Files.createDirectories(root.resolve("docs")).resolve("guide.ditamap"), "");
        Path filter = Files.writeString(root.resolve("docs/prod.ditaval"), "");
        SourceInfo info = new SourceInfo(root, new SourceInfo.Git(root, "0123456789", "main",
            "https://gitlab.example.com/docs/guide", Set.of("docs/guide.ditamap")), null);

        var lines = GoogleDocRenderer.banner(info, map, List.of(filter.toString()),
            Instant.parse("2026-12-18T09:05:00Z"));

        assertEquals(List.of(
            new HtmlDocumentBuilder.BannerLine("Input", "docs/guide.ditamap"),
            new HtmlDocumentBuilder.BannerLine("Commit", "0123456",
                "https://gitlab.example.com/docs/guide/-/commit/0123456789",
                " on main (with uncommitted changes)"),
            new HtmlDocumentBuilder.BannerLine("DITAVAL", "docs/prod.ditaval"),
            new HtmlDocumentBuilder.BannerLine("Built", "2026-12-18 09:05 UTC")), lines);
    }

    @Test
    void banner_withoutGitOrFilter(@TempDir Path dir) {
        var lines = GoogleDocRenderer.banner(new SourceInfo(dir, null, null), dir.resolve("guide.ditamap"),
            List.of(), Instant.parse("2026-12-18T09:05:00Z"));
        assertEquals("none (not in a Git repository)", lines.get(1).text());
        assertEquals("none", lines.get(2).text());
    }

    @Test
    void options_parseNamedArguments() {
        var o = GoogleDocRenderer.Options.parse(Map.of(
            "docId", "abc", "imageMaxWidth", "300", "banner", "no",
            "filter", "/a/prod.ditaval" + File.pathSeparator + "/a/beta.ditaval"));
        assertEquals("abc", o.docId());
        assertEquals(300, o.imageMaxWidth());
        assertFalse(o.banner());
        assertTrue(o.sourceLinks());
        assertEquals("pygments", o.highlightStyle());
        assertEquals("rsvg-convert", o.rsvg());
        assertEquals(List.of("/a/prod.ditaval", "/a/beta.ditaval"), o.filters());
        assertEquals(List.of(), GoogleDocRenderer.Options.parse(Map.of()).filters());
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

package org.dita.googledoc;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HtmlDocumentBuilderTest {

    private static Path page(Path dir, String name, String article) throws Exception {
        Path file = dir.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
            <!DOCTYPE html><html><head><link rel="stylesheet" href="commonltr.css"></head>
            <body><nav class="toc">TOC</nav><main role="main">%s</main></body></html>
            """.formatted(article));
        return file;
    }

    private static Document build(List<HtmlDocumentBuilder.Part> parts) throws Exception {
        return Jsoup.parse(HtmlDocumentBuilder.build("My map", parts, 468));
    }

    @Test
    void build_mergesPagesInOrderAndShiftsHeadings(@TempDir Path dir) throws Exception {
        Path a = page(dir, "a.html", "<article id=\"a\"><h1>A</h1><p>Alpha</p></article>");
        Path b = page(dir, "sub/b.html", "<article id=\"b\"><h1>B</h1><h2>B section</h2></article>");

        Document doc = build(List.of(
            new HtmlDocumentBuilder.Page(a, 0),
            new HtmlDocumentBuilder.Page(b, 1)));

        assertEquals("My map", doc.title());
        assertEquals("A", doc.selectFirst("h1").text());
        assertEquals("B", doc.selectFirst("h2").text());
        assertEquals("B section", doc.selectFirst("h3").text());
        assertTrue(doc.body().text().indexOf("Alpha") < doc.body().text().indexOf("B section"));
        assertNull(doc.selectFirst("nav"), "navigation is dropped");
        assertNull(doc.selectFirst("link"), "external stylesheets are dropped");
    }

    @Test
    void build_addsTitleOnlyHeadings(@TempDir Path dir) throws Exception {
        Path a = page(dir, "a.html", "<article id=\"a\"><h1>A</h1></article>");
        Document doc = build(List.of(
            new HtmlDocumentBuilder.Heading("Part one", 0),
            new HtmlDocumentBuilder.Page(a, 1)));
        assertEquals("Part one", doc.selectFirst("h1").text());
        assertEquals("A", doc.selectFirst("h2").text());
    }

    @Test
    void build_restylesDraftCommentsCodeAndNotes(@TempDir Path dir) throws Exception {
        Path a = page(dir, "a.html", """
            <article id="a"><h1>A</h1>
            <div class="draft-comment" style="background-color: #99FF99; border: 1pt black solid;">
              <strong>Draft comment: </strong>jdoe<br>Check this.</div>
            <pre class="pre codeblock"><code>oc get pods</code></pre>
            <p>Run <code class="ph codeph">oc</code>.</p>
            <div class="note"><span class="note__title">Note:</span> Careful.</div>
            </article>""");

        Document doc = build(List.of(new HtmlDocumentBuilder.Page(a, 0)));

        assertEquals(HtmlDocumentBuilder.DRAFT_STYLE, doc.selectFirst(".draft-comment").attr("style"));
        var pre = doc.selectFirst("pre");
        assertEquals("td", pre.parent().tagName(), "code blocks sit in a shaded table cell");
        assertEquals(HtmlDocumentBuilder.CODE_CELL_STYLE, pre.parent().attr("style"));
        assertEquals(HtmlDocumentBuilder.CODE_BLOCK_FONT, pre.selectFirst("> span").attr("style"));
        assertEquals("oc get pods", pre.text());
        assertNull(doc.selectFirst("code"), "code elements become styled spans");
        assertEquals(HtmlDocumentBuilder.CODE_FONT, doc.selectFirst("p span").attr("style"));
        assertTrue(doc.selectFirst(".note__title").attr("style").contains("bold"));
    }

    @Test
    void build_rewritesLinksBetweenMergedPages(@TempDir Path dir) throws Exception {
        Path a = page(dir, "a.html", """
            <article id="topic-a"><h1>A</h1>
            <a href="b.html#topic-b__step">step</a>
            <a href="b.html">whole page</a>
            <a href="missing.html">gone</a>
            <a href="https://example.com">web</a>
            </article>""");
        Path b = page(dir, "b.html", "<article id=\"topic-b\"><h1>B</h1></article>");

        Document doc = build(List.of(
            new HtmlDocumentBuilder.Page(a, 0), new HtmlDocumentBuilder.Page(b, 0)));

        assertNotNull(doc.selectFirst("a[href=#topic-b__step]"));
        assertNotNull(doc.selectFirst("a[href=#topic-b]"));
        assertNotNull(doc.selectFirst("a[href=https://example.com]"));
        assertNull(doc.selectFirst("a[href=missing.html]"));
        assertTrue(doc.body().text().contains("gone"), "unresolvable links keep their text");
    }

    @Test
    void build_embedsAndScalesImages(@TempDir Path dir) throws Exception {
        Path img = dir.resolve("images/wide.png");
        Files.createDirectories(img.getParent());
        ImageIO.write(new BufferedImage(936, 100, BufferedImage.TYPE_INT_RGB), "png", img.toFile());
        Path a = page(dir, "a.html", """
            <article id="a"><h1>A</h1><img src="images/wide.png"><img src="images/none.png"></article>""");

        Document doc = build(List.of(new HtmlDocumentBuilder.Page(a, 0)));

        var image = doc.selectFirst("img");
        assertTrue(image.attr("src").startsWith("data:image/png;base64,"));
        assertEquals("468", image.attr("width"));
        assertEquals("50", image.attr("height"));
        assertEquals(1, doc.select("img").size(), "a missing image becomes a text placeholder");
        assertTrue(doc.body().text().contains("[image: images/none.png]"));
    }

    @Test
    void build_flattensDefinitionLists(@TempDir Path dir) throws Exception {
        Path a = page(dir, "a.html", """
            <article id="a"><h1>A</h1>
            <dl class="dl"><dt class="dt dlterm">DITA</dt><dd class="dd"><p>An XML standard.</p></dd></dl>
            </article>""");

        Document doc = build(List.of(new HtmlDocumentBuilder.Page(a, 0)));

        assertNull(doc.selectFirst("dl, dt, dd"));
        assertEquals("DITA", doc.selectFirst("p > strong").text());
        assertTrue(doc.selectFirst("div[style*=margin-left]").text().contains("An XML standard."));
    }

    @Test
    void build_removesInlineSvg(@TempDir Path dir) throws Exception {
        Path a = page(dir, "a.html", """
            <article id="a"><h1>A</h1>
            <table class="hazardstatement"><tr><td><svg class="hazardsymbol"><path d="M0"/></svg>WARNING</td></tr></table>
            <div class="svg-container"><svg><circle r="4"/></svg></div>
            </article>""");

        Document doc = build(List.of(new HtmlDocumentBuilder.Page(a, 0)));

        assertNull(doc.selectFirst("svg"), "inline SVG breaks Google's import styles");
        assertTrue(doc.body().text().contains("WARNING"));
        assertTrue(doc.body().text().contains("[SVG image]"));
    }
}

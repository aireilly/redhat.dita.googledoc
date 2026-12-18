package org.dita.googledoc;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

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
        return build(parts, HtmlDocumentBuilder.Settings.defaults());
    }

    private static Document build(List<HtmlDocumentBuilder.Part> parts,
                                  HtmlDocumentBuilder.Settings settings) throws Exception {
        return Jsoup.parse(HtmlDocumentBuilder.build("My map", parts, settings));
    }

    private static HtmlDocumentBuilder.Settings withSvg(SvgRasterizer svg) {
        return new HtmlDocumentBuilder.Settings(468, svg, null, List.of());
    }

    private static byte[] png(int width, int height) throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }

    /** Stands in for rsvg-convert: returns a fixed PNG and records the SVG it was given. */
    private static final class FakeRasterizer extends SvgRasterizer {
        final byte[] png;
        final List<String> inputs = new ArrayList<>();

        FakeRasterizer(byte[] png) {
            super("fake");
            this.png = png;
        }

        @Override
        public byte[] toPng(Path svg) {
            inputs.add(svg.getFileName().toString());
            return png;
        }

        @Override
        public byte[] toPng(String svgMarkup) {
            inputs.add(svgMarkup);
            return png;
        }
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
    void build_tagsDraftCommentsCodeAndNotesForWordStyles(@TempDir Path dir) throws Exception {
        Path a = page(dir, "a.html", """
            <article id="a"><h1 id="ariaid-title1">A</h1>
            <div class="draft-comment" style="background-color: #99FF99; border: 1pt black solid;">
              <strong>Draft comment: </strong>jdoe<br>Check this.</div>
            <pre class="pre codeblock"><code>oc get pods</code></pre>
            <p>Run <code class="ph codeph">oc</code> and press <kbd>Enter</kbd>.</p>
            <div class="note"><span class="note__title">Note:</span> Careful.</div>
            </article>""");

        Document doc = build(List.of(new HtmlDocumentBuilder.Page(a, 0)));

        var draft = doc.selectFirst(".draft-comment");
        assertEquals(HtmlDocumentBuilder.DRAFT_STYLE, draft.attr("data-custom-style"));
        assertFalse(draft.hasAttr("style"));
        var pre = doc.selectFirst("pre");
        assertEquals("oc get pods", pre.text());
        assertFalse(pre.hasAttr("class"), "no language, so no token coloring");
        assertFalse(pre.selectFirst("code").hasAttr("class"));
        assertEquals("Enter", doc.select("p code").last().text(), "kbd becomes code");
        assertEquals(HtmlDocumentBuilder.NOTE_STYLE, doc.selectFirst("div.note").attr("data-custom-style"));
        assertEquals("Note:", doc.selectFirst(".note__title > strong").text());
        assertEquals("a", doc.selectFirst("h1").id(), "the topic heading carries the article id");
    }

    @Test
    void build_separatesAdjacentNotes(@TempDir Path dir) throws Exception {
        Path a = page(dir, "a.html", """
            <article id="a"><h1>A</h1>
            <div class="note tip"><span class="note__title">Tip:</span> One.</div>
            <div class="note warning"><span class="note__title">Warning:</span> Two.</div>
            <p>Between.</p>
            <div class="note"><span class="note__title">Note:</span> Three.</div>
            </article>""");

        Document doc = build(List.of(new HtmlDocumentBuilder.Page(a, 0)));

        var gaps = doc.select("div[data-custom-style=" + HtmlDocumentBuilder.NOTE_GAP_STYLE + "]");
        assertEquals(1, gaps.size(), "only notes in a row get a gap");
        assertTrue(gaps.first().previousElementSibling().hasClass("tip"));
        assertTrue(gaps.first().nextElementSibling().hasClass("warning"));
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
    void build_keepsOnlyTheCodeLanguageForHighlighting(@TempDir Path dir) throws Exception {
        Path a = page(dir, "a.html", """
            <article id="a"><h1>A</h1>
            <pre class="pre codeblock language-yaml"><code><span class="ph token key">kind</span>: Pod</code></pre>
            <pre class="pre codeblock language-terminal"><code>oc get pods</code></pre>
            <pre class="pre codeblock"><code class="language-JSON">{}</code></pre>
            </article>""");

        Document doc = build(List.of(new HtmlDocumentBuilder.Page(a, 0)));

        var pres = doc.select("pre");
        assertEquals("yaml", pres.get(0).className());
        assertEquals("kind: Pod", pres.get(0).text(), "token spans keep their text");
        assertEquals("bash", pres.get(1).className(), "terminal maps to a language pandoc knows");
        assertEquals("json", pres.get(2).className(), "a language on the code element counts too");
        assertTrue(doc.select("pre code[class]").isEmpty());
    }

    @Test
    void build_convertsInlineSvgToPng(@TempDir Path dir) throws Exception {
        Path a = page(dir, "a.html", """
            <article id="a"><h1>A</h1>
            <table class="hazardstatement"><tr><td><svg class="hazardsymbol"><path d="M0"/></svg>WARNING</td></tr></table>
            <div class="svg-container"><svg width="100" height="50" viewBox="0 0 100 50"><rect width="100" height="50"/></svg></div>
            </article>""");
        FakeRasterizer svg = new FakeRasterizer(png(200, 100));

        Document doc = build(List.of(new HtmlDocumentBuilder.Page(a, 0)), withSvg(svg));

        assertNull(doc.selectFirst("svg"));
        assertEquals(1, svg.inputs.size(), "the hazard symbol is dropped, not converted");
        String markup = svg.inputs.get(0);
        assertTrue(markup.contains("viewBox=\"0 0 100 50\""), "SVG attribute case survives: " + markup);
        assertTrue(markup.contains("xmlns=\"http://www.w3.org/2000/svg\""));
        assertTrue(markup.contains("<rect width=\"100\" height=\"50\"></rect>")
            || markup.contains("<rect width=\"100\" height=\"50\" />"), markup);
        var img = doc.selectFirst("div.svg-container img");
        assertTrue(img.attr("src").startsWith("data:image/png;base64,"));
        assertEquals("100", img.attr("width"), "a 2x PNG shows at the SVG's own size");
        assertEquals("50", img.attr("height"));
    }

    @Test
    void build_convertsSvgImageFiles(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("big.svg"), "<svg xmlns=\"http://www.w3.org/2000/svg\"/>");
        Files.writeString(dir.resolve("sized.svg"), "<svg xmlns=\"http://www.w3.org/2000/svg\"/>");
        Path a = page(dir, "a.html", """
            <article id="a"><h1>A</h1>
            <img class="image" src="big.svg" alt="Big diagram">
            <img class="image" src="sized.svg" width="120">
            </article>""");
        FakeRasterizer svg = new FakeRasterizer(png(1200, 600));

        Document doc = build(List.of(new HtmlDocumentBuilder.Page(a, 0)), withSvg(svg));

        assertEquals(List.of("big.svg", "sized.svg"), svg.inputs);
        var imgs = doc.select("img");
        assertTrue(imgs.get(0).attr("src").startsWith("data:image/png;base64,"));
        assertEquals("468", imgs.get(0).attr("width"), "scaled down to the page width");
        assertEquals("234", imgs.get(0).attr("height"));
        assertEquals("Big diagram", imgs.get(0).attr("alt"));
        assertEquals("120", imgs.get(1).attr("width"), "the width from the DITA source wins");
        assertEquals("60", imgs.get(1).attr("height"));
    }

    @Test
    void build_keepsSvgPlaceholdersWhenConversionFails(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("pic.svg"), "<svg xmlns=\"http://www.w3.org/2000/svg\"/>");
        Path a = page(dir, "a.html", """
            <article id="a"><h1>A</h1><img src="pic.svg"><svg><circle r="4"/></svg></article>""");
        SvgRasterizer missing = new SvgRasterizer(dir.resolve("no-rsvg").toString());

        Document doc = build(List.of(new HtmlDocumentBuilder.Page(a, 0)), withSvg(missing));

        assertNull(doc.selectFirst("svg"));
        assertNull(doc.selectFirst("img"));
        assertTrue(doc.body().text().contains("[image: pic.svg]"));
        assertTrue(doc.body().text().contains("[SVG image]"));
    }

    @Test
    void build_addsSourceLineUnderTopicHeading(@TempDir Path dir) throws Exception {
        Path repo = Files.createDirectories(dir.resolve("repo/topics"));
        Path topicA = Files.writeString(repo.resolve("a.dita"), "<topic/>");
        Path topicB = Files.writeString(repo.resolve("b b.dita"), "<topic/>");
        Path a = page(dir, "a.html", "<article id=\"a\"><h1>A</h1><p>Alpha</p></article>");
        Path b = page(dir, "b.html", "<article id=\"b\"><h1>B</h1></article>");
        SourceInfo info = new SourceInfo(dir, new SourceInfo.Git(dir.resolve("repo").toRealPath(),
            "0123456789abcdef", "main", "https://gitlab.example.com/docs/guide",
            Set.of("topics/b b.dita")), null);

        Document doc = build(List.of(
                new HtmlDocumentBuilder.Page(a, 0, topicA), new HtmlDocumentBuilder.Page(b, 0, topicB)),
            new HtmlDocumentBuilder.Settings(468, null, info, List.of()));

        var lines = doc.select("div[data-custom-style=" + HtmlDocumentBuilder.SOURCE_STYLE + "]");
        assertEquals(2, lines.size());
        assertEquals("h1", lines.get(0).previousElementSibling().tagName(), "right under the heading");
        assertEquals("Source: topics/a.dita @ 0123456", lines.get(0).text());
        assertEquals("https://gitlab.example.com/docs/guide/-/blob/0123456789abcdef/topics/a.dita",
            lines.get(0).selectFirst("a").attr("href"));
        assertEquals("Source: topics/b b.dita @ 0123456 (uncommitted changes)", lines.get(1).text());
        assertTrue(lines.get(1).selectFirst("a").attr("href").endsWith("/topics/b%20b.dita"));
    }

    @Test
    void build_addsBannerFirst(@TempDir Path dir) throws Exception {
        Path a = page(dir, "a.html", "<article id=\"a\"><h1>A</h1></article>");
        var banner = List.of(
            new HtmlDocumentBuilder.BannerLine("Commit", "0123456",
                "https://github.com/o/r/commit/0123456", " on main"),
            new HtmlDocumentBuilder.BannerLine("DITAVAL", "none"));

        Document doc = build(List.of(new HtmlDocumentBuilder.Page(a, 0)),
            new HtmlDocumentBuilder.Settings(468, null, null, banner));

        var div = doc.body().child(0);
        assertEquals(HtmlDocumentBuilder.BUILD_INFO_STYLE, div.attr("data-custom-style"));
        assertEquals("Commit: 0123456 on main", div.child(0).text());
        assertEquals("https://github.com/o/r/commit/0123456", div.selectFirst("a").attr("href"));
        assertEquals("DITAVAL: none", div.child(1).text());
        assertEquals("Commit:", div.selectFirst("strong").text().strip());
    }

    private static final Instant BUILT = Instant.parse("2026-12-18T14:00:00Z");

    private static Document buildComments(Path dir, String body) throws Exception {
        Path a = page(dir, "a.html", "<article id=\"a\"><h1>Topic</h1><div class=\"body\">"
            + body + "</div></article>");
        return build(List.of(new HtmlDocumentBuilder.Page(a, 0)),
            new HtmlDocumentBuilder.Settings(468, null, null, List.of(), BUILT));
    }

    private static String draft(String attrs, String text) {
        return "<span class=\"googledoc-draft-comment\" " + attrs + ">" + text + "</span>";
    }

    /** The element holding comment {@code id}'s start marker, and the one holding its end. */
    private static Element[] range(Document doc, String id) {
        return new Element[] {
            doc.selectFirst("span.comment-start[id=" + id + "]").parent(),
            doc.selectFirst("span.comment-end[id=" + id + "]").parent()};
    }

    @Test
    void draftComments_insideAParagraphMarkThatParagraph(@TempDir Path dir) throws Exception {
        Document doc = buildComments(dir, "<p>Run the installer "
            + draft("data-author=\"jdoe\" data-time=\"2026-12-01\"", "Is this right?")
            + " to set up the cluster.</p>");

        assertNull(doc.selectFirst("span.googledoc-draft-comment"));
        var p = doc.selectFirst("p");
        assertEquals("Run the installer to set up the cluster.",
            p.ownText().replaceAll("\\s+", " ").strip(), "the sentence stays one paragraph");
        var start = p.child(0);
        assertEquals("comment-start", start.className(), "the start comes first");
        assertEquals("1", start.id());
        assertEquals("jdoe", start.attr("author"));
        assertEquals("2026-12-01T00:00:00Z", start.attr("date"));
        assertEquals("Is this right?", start.text());
        var end = p.children().last();
        assertEquals("comment-end", end.className(), "the end comes last");
        assertEquals("1", end.id());
    }

    @Test
    void draftComments_onTheirOwnMarkTheBlockBefore(@TempDir Path dir) throws Exception {
        Document doc = buildComments(dir, "<p>Intro.</p><p>The operator manages the workload.</p>"
            + draft("data-author=\"Ann Smith\" data-disposition=\"open\"",
                "Rewrite   this.<br>Second paragraph.")
            + "<p>After.</p>");

        var range = range(doc, "1");
        assertEquals("The operator manages the workload.", range[0].ownText().strip());
        assertSame(range[0], range[1]);
        var start = doc.selectFirst("span.comment-start");
        assertEquals("Ann Smith", start.attr("author"));
        assertEquals("2026-12-18T14:00:00Z", start.attr("date"), "no time: the build time");
        assertEquals("Rewrite this. Second paragraph. Disposition: open", start.text());
        assertNull(start.selectFirst("br"), "Google Docs drops line breaks in comments");
    }

    @Test
    void draftComments_firstInTheBodyMarkTheBlockAfter(@TempDir Path dir) throws Exception {
        Document doc = buildComments(dir, draft("", "Check this list.")
            + "<ul><li>One</li><li>Two</li></ul>");

        var range = range(doc, "1");
        assertEquals("One", range[0].ownText());
        assertEquals("Two", range[1].ownText(), "the whole list is marked");
        assertEquals(HtmlDocumentBuilder.UNKNOWN_AUTHOR,
            doc.selectFirst("span.comment-start").attr("author"));
    }

    @Test
    void draftComments_withNoTextNearbyMarkTheHeading(@TempDir Path dir) throws Exception {
        Document doc = buildComments(dir, "<pre>oc get pods</pre>" + draft("", "Explain the command."));

        assertEquals("h1", range(doc, "1")[0].tagName());
        assertEquals("oc get pods", doc.selectFirst("pre").text(), "code blocks stay untouched");
    }

    @Test
    void draftComments_inAListItemMarkThatItem(@TempDir Path dir) throws Exception {
        Document doc = buildComments(dir, "<ol><li>First</li><li>Second "
            + draft("", "Typo?") + "</li></ol><p>" + draft("", "Alone.") + "</p><p>Last.</p>");

        assertEquals("Second", range(doc, "1")[0].ownText().strip());
        var list = range(doc, "2");
        assertEquals("First", list[0].ownText().strip(),
            "a comment alone in a paragraph marks the block before it, here the whole list");
        assertEquals("Second", list[1].ownText().strip());
        assertEquals(1, doc.select("p").size(), "the paragraph that held only the comment goes");
    }

    @Test
    void draftComments_inATaskStepMarkTheStepText(@TempDir Path dir) throws Exception {
        Document doc = buildComments(dir, "<ol class=\"steps\"><li class=\"step\">"
            + "<span class=\"ph cmd\">Install the plugin." + draft("", "Mention --force.") + "</span>"
            + "<ol class=\"substeps\"><li>Go to the directory.</li></ol></li></ol>");

        var range = range(doc, "1");
        assertEquals("span", range[0].tagName());
        assertTrue(range[0].hasClass("cmd"), "the step text, not its substeps");
        assertSame(range[0], range[1]);
    }

    @Test
    void draftComments_getUniqueIdsAcrossPages(@TempDir Path dir) throws Exception {
        Path a = page(dir, "a.html", "<article id=\"a\"><h1>A</h1><p>x "
            + draft("", "one") + "</p></article>");
        Path b = page(dir, "b.html", "<article id=\"b\"><h1>B</h1><p>y "
            + draft("", "two") + draft("", "three") + "</p></article>");

        Document doc = build(List.of(
            new HtmlDocumentBuilder.Page(a, 0), new HtmlDocumentBuilder.Page(b, 0)));

        assertEquals(List.of("1", "2", "3"), doc.select("span.comment-start").eachAttr("id"));
        assertEquals(3, doc.select("span.comment-end").size());
    }

    @Test
    void commentDate_readsCommonTimeFormats() {
        assertEquals("2026-12-01T00:00:00Z", HtmlDocumentBuilder.commentDate("2026-12-01", BUILT));
        assertEquals("2026-12-01T10:30:00Z",
            HtmlDocumentBuilder.commentDate("2026-12-01T10:30:00", BUILT));
        assertEquals("2026-12-01T09:30:00Z",
            HtmlDocumentBuilder.commentDate("2026-12-01T10:30:00+01:00", BUILT));
        assertEquals("2026-12-18T14:00:00Z", HtmlDocumentBuilder.commentDate("last Tuesday", BUILT));
        assertEquals("2026-12-18T14:00:00Z", HtmlDocumentBuilder.commentDate("", BUILT));
        assertEquals("2026-12-18T14:00:00Z", HtmlDocumentBuilder.commentDate(null, BUILT));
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

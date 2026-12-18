package org.dita.googledoc;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Entities;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Merges the HTML5 pages that DITA-OT generates for a map into one HTML document for
 * pandoc to convert to .docx. Elements that need a Word style from the reference.docx get
 * a {@code data-custom-style} attribute, which pandoc maps to that paragraph style.
 */
public final class HtmlDocumentBuilder {

    /** One piece of the merged document, in map order. */
    public sealed interface Part permits Page, Heading {}

    /**
     * A generated HTML page, nested {@code depth} levels deep in the map, generated from the
     * DITA file {@code source}, which is null when unknown.
     */
    public record Page(Path htmlFile, int depth, Path source) implements Part {
        public Page(Path htmlFile, int depth) {
            this(htmlFile, depth, null);
        }
    }

    /** One line of the build banner: a bold label, then text, linked when href is set. */
    public record BannerLine(String label, String text, String href, String suffix) {
        public BannerLine(String label, String text) {
            this(label, text, null, null);
        }
    }

    /**
     * How to build the document. {@code svg} converts SVG images to PNG, and null leaves them
     * as placeholders. {@code source} adds a source line under each topic heading, and null
     * leaves it out. An empty {@code banner} leaves the build banner out. {@code built} dates
     * draft comments that have no time of their own.
     */
    public record Settings(double imageMaxWidth, SvgRasterizer svg, SourceInfo source,
                           List<BannerLine> banner, Instant built) {
        public Settings(double imageMaxWidth, SvgRasterizer svg, SourceInfo source,
                        List<BannerLine> banner) {
            this(imageMaxWidth, svg, source, banner, Instant.now());
        }

        public static Settings defaults() {
            return new Settings(468, null, null, List.of());
        }
    }

    /** A topichead or other title-only map entry. */
    public record Heading(String text, int depth) implements Part {}

    /** Paragraph styles defined in reference.docx (see scripts/make-reference-docx.py). */
    static final String DRAFT_STYLE = "Draft Comment";
    static final String NOTE_STYLE = "Note";
    static final String NOTE_GAP_STYLE = "Note Gap";
    static final String BUILD_INFO_STYLE = "Build Info";
    static final String SOURCE_STYLE = "Source Link";

    /** The span that xsl/googledoc-html5.xsl makes of each draft comment. */
    static final String DRAFT_COMMENT_CLASS = "googledoc-draft-comment";

    /** The author of a draft comment without one. */
    static final String UNKNOWN_AUTHOR = "Draft comment";

    /** Elements whose content pandoc writes as one paragraph, so a comment can mark it. */
    private static final Set<String> TEXT_BLOCKS = Set.of(
        "p", "h1", "h2", "h3", "h4", "h5", "h6", "li", "dt", "dd", "td", "th",
        "caption", "figcaption");

    /** Containers that are neither running text nor paragraphs. */
    private static final Set<String> NON_INLINE = Set.of(
        "body", "main", "nav", "aside", "header", "footer", "tbody", "thead", "tfoot", "tr",
        "colgroup", "col", "figure", "details", "summary");

    /** Elements that hold paragraphs of their own. */
    private static final Set<String> BLOCKS = Set.of(
        "p", "div", "ul", "ol", "dl", "table", "pre", "blockquote", "figure", "section",
        "article", "h1", "h2", "h3", "h4", "h5", "h6");

    /**
     * Code languages that pandoc does not know, mapped to one it highlights. DITA content
     * converted from AsciiDoc often marks shell commands as {@code terminal}.
     */
    private static final Map<String, String> LANGUAGE_ALIASES = Map.of(
        "terminal", "bash", "shell", "bash", "sh", "bash", "console", "bash",
        "shellsession", "bash", "yml", "yaml");

    private static final Map<String, String> IMAGE_TYPES = Map.of(
        "png", "image/png", "jpg", "image/jpeg", "jpeg", "image/jpeg",
        "gif", "image/gif", "bmp", "image/bmp", "webp", "image/webp");

    private HtmlDocumentBuilder() {}

    public static String build(String title, List<Part> parts, Settings settings)
            throws IOException {
        Document out = Document.createShell("");
        out.head().appendElement("meta").attr("charset", "UTF-8");
        out.title(title);

        Map<Page, Element> contents = new LinkedHashMap<>();
        Map<String, String> pageAnchors = new HashMap<>();
        for (Part part : parts) {
            if (part instanceof Page page) {
                Document doc = Jsoup.parse(page.htmlFile().toFile(), "UTF-8");
                Element content = doc.selectFirst("main article");
                if (content == null) content = doc.selectFirst("article");
                if (content == null) content = doc.body();
                contents.put(page, content);
                pageAnchors.put(page.htmlFile().getFileName().toString(), content.id());
            }
        }

        appendBanner(out.body(), settings.banner());
        AtomicInteger commentIds = new AtomicInteger();
        for (Part part : parts) {
            if (part instanceof Heading h) {
                out.body().appendElement("h" + headingLevel(1, h.depth())).text(h.text());
            } else if (part instanceof Page page) {
                Element content = contents.get(page);
                clean(content, page, pageAnchors, settings, commentIds);
                out.body().appendChild(content);
            }
        }
        return out.outerHtml();
    }

    static void clean(Element content, Page page, Map<String, String> pageAnchors,
                      Settings settings, AtomicInteger commentIds) {
        content.select("nav, header, footer, script, link, style, .related-links").remove();
        rasterizeInlineSvg(content, settings.svg(), settings.imageMaxWidth());
        anchorTopicHeading(content);
        shiftHeadings(content, page.depth());
        draftComments(content, settings.built(), commentIds);
        addSourceLine(content, page.source(), settings.source());
        styleDraftContent(content);
        styleNotes(content);
        codeLanguages(content);
        rewriteLinks(content, pageAnchors);
        embedImages(content, page.htmlFile().getParent(), settings);
    }

    /**
     * The build banner at the top of the document: what was built, from which commit, with
     * which DITAVAL filter, and when.
     */
    static void appendBanner(Element body, List<BannerLine> lines) {
        if (lines.isEmpty()) return;
        Element banner = body.appendElement("div").attr("data-custom-style", BUILD_INFO_STYLE);
        for (BannerLine line : lines) {
            Element p = banner.appendElement("p");
            p.appendElement("strong").text(line.label() + ": ");
            if (line.href() != null) {
                p.appendElement("a").attr("href", line.href()).text(line.text());
            } else {
                p.appendText(line.text());
            }
            if (line.suffix() != null) p.appendText(line.suffix());
        }
    }

    /**
     * Adds "Source: path @ commit" under the topic's title heading, linked to the file on
     * the Git host, so reviewers can find the file to change.
     */
    static void addSourceLine(Element content, Path source, SourceInfo info) {
        if (source == null || info == null) return;
        Element p = new Element("p").appendText("Source: ");
        String url = info.fileUrl(source);
        String path = info.displayPath(source);
        if (url != null) {
            p.appendElement("a").attr("href", url).text(path);
        } else {
            p.appendText(path);
        }
        if (info.hasGit()) p.appendText(" @ " + info.shortCommit());
        if (info.isDirty(source)) p.appendText(" (uncommitted changes)");
        Element line = new Element("div").attr("data-custom-style", SOURCE_STYLE).appendChild(p);

        Element heading = content.selectFirst("h1, h2, h3, h4, h5, h6");
        if (heading != null) {
            heading.after(line);
        } else {
            content.prependChild(line);
        }
    }

    /**
     * Word can't show inline SVG. The decorative hazard symbols go, and any other inline
     * SVG becomes a PNG, or a placeholder when it cannot be converted.
     */
    static void rasterizeInlineSvg(Element content, SvgRasterizer rasterizer, double maxWidth) {
        content.select("svg.hazardsymbol").remove();
        for (Element svg : content.select("svg")) {
            byte[] png = rasterizer == null ? null : rasterizer.toPng(svgMarkup(svg));
            Element img = png == null ? null : pngImage(png, maxWidth);
            svg.replaceWith(img != null ? img : new Element("span").text("[SVG image]"));
        }
    }

    /** The element as a standalone SVG file, in XML syntax. */
    private static String svgMarkup(Element svg) {
        Element copy = svg.clone();
        if (!copy.hasAttr("xmlns")) copy.attr("xmlns", "http://www.w3.org/2000/svg");
        if (!copy.hasAttr("xmlns:xlink") && copy.outerHtml().contains("xlink:")) {
            copy.attr("xmlns:xlink", "http://www.w3.org/1999/xlink");
        }
        Document doc = Document.createShell("");
        doc.outputSettings().syntax(Document.OutputSettings.Syntax.xml)
            .escapeMode(Entities.EscapeMode.xhtml).prettyPrint(false);
        doc.body().appendChild(copy);
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" + copy.outerHtml();
    }

    /**
     * An image element for PNG bytes from {@link SvgRasterizer}, sized to the SVG's own size
     * and scaled down to {@code maxWidth}. Returns null if the bytes are not an image.
     */
    private static Element pngImage(byte[] png, double maxWidth) {
        BufferedImage image;
        try {
            image = ImageIO.read(new ByteArrayInputStream(png));
        } catch (IOException e) {
            image = null;
        }
        if (image == null) return null;
        Element img = new Element("img").attr("src",
            "data:image/png;base64," + Base64.getEncoder().encodeToString(png));
        size(img, image.getWidth() / (double) SvgRasterizer.ZOOM,
            image.getHeight() / (double) SvgRasterizer.ZOOM, maxWidth);
        return img;
    }

    /**
     * pandoc drops the id of an {@code <article>}, so links to a whole topic would break.
     * The topic's title heading takes the article id instead of DITA-OT's
     * {@code ariaid-title} id, which repeats on every page.
     */
    static void anchorTopicHeading(Element content) {
        if (content.id().isEmpty()) return;
        Element heading = content.selectFirst("h1, h2, h3, h4, h5, h6");
        if (heading != null) heading.id(content.id());
    }

    /** Pushes each heading down by the page's depth in the map, so nesting survives the merge. */
    static void shiftHeadings(Element content, int depth) {
        if (depth <= 0) return;
        for (Element h : content.select("h1, h2, h3, h4, h5, h6")) {
            int level = h.tagName().charAt(1) - '0';
            h.tagName("h" + headingLevel(level, depth));
        }
    }

    private static int headingLevel(int level, int depth) {
        return Math.min(6, level + depth);
    }

    /**
     * Inline code elements become {@code <code>}, which pandoc gives the Verbatim Char
     * style. A code block keeps only its language as its class, for example {@code yaml}
     * from {@code language-yaml}, so pandoc colors its tokens. Blocks without a language
     * stay plain.
     */
    static void codeLanguages(Element content) {
        content.select("kbd, samp, tt").tagName("code");
        for (Element pre : content.select("pre")) {
            String language = language(pre);
            for (Element code : pre.select("code")) {
                if (language == null) language = language(code);
                code.removeAttr("class");
            }
            pre.removeAttr("class");
            if (language != null) pre.addClass(language);
        }
    }

    private static String language(Element e) {
        for (String cls : e.classNames()) {
            if (cls.startsWith("language-") && cls.length() > "language-".length()) {
                String language = cls.substring("language-".length()).toLowerCase(Locale.ROOT);
                return LANGUAGE_ALIASES.getOrDefault(language, language);
            }
        }
        return null;
    }

    /**
     * Turns each draft comment span into a Word comment, which Drive imports as a Google Docs
     * comment by the same author. A comment inside a paragraph marks that paragraph. A comment
     * on its own between blocks marks the block before it, or the block after it if it comes
     * first, or else the topic heading.
     */
    static void draftComments(Element content, Instant built, AtomicInteger ids) {
        for (Element span : content.select("span." + DRAFT_COMMENT_CLASS)) {
            Element[] range = commentRange(span, content);
            Element parent = span.parent();
            span.remove();
            // A paragraph that held only the comment would become an empty paragraph.
            if (parent != null && parent.normalName().equals("p") && !hasOtherText(parent)) {
                parent.remove();
            }
            if (range == null) continue;

            String id = String.valueOf(ids.incrementAndGet());
            String author = span.attr("data-author").isBlank()
                ? UNKNOWN_AUTHOR : span.attr("data-author").strip();
            Element start = new Element("span").addClass("comment-start").attr("id", id)
                .attr("author", author).attr("date", commentDate(span.attr("data-time"), built));
            List<String> lines = commentLines(span);
            if (!span.attr("data-disposition").isBlank()) {
                lines.add("Disposition: " + span.attr("data-disposition").strip());
            }
            // Google Docs drops line breaks in imported comments, so the lines join with spaces.
            start.text(String.join(" ", lines));
            // After the starts of earlier comments on the same text, so they stay in order.
            int at = 0;
            while (at < range[0].childNodeSize()
                    && range[0].childNode(at) instanceof Element e && e.hasClass("comment-start")) {
                at++;
            }
            range[0].insertChildren(at, start);
            range[1].appendChild(new Element("span").addClass("comment-end").attr("id", id));
        }
    }

    /** The comment text, one entry per line, with whitespace collapsed. */
    private static List<String> commentLines(Element span) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (org.jsoup.nodes.Node node : span.childNodes()) {
            if (node instanceof Element e && e.tagName().equals("br")) {
                lines.add(line.toString());
                line.setLength(0);
            } else if (node instanceof Element e) {
                line.append(e.wholeText());
            } else if (node instanceof org.jsoup.nodes.TextNode t) {
                line.append(t.getWholeText());
            }
        }
        lines.add(line.toString());
        lines.replaceAll(l -> l.replaceAll("\\s+", " ").strip());
        lines.removeIf(String::isEmpty);
        if (lines.isEmpty()) lines.add("(empty draft comment)");
        return lines;
    }

    /**
     * The first and last text blocks that the comment marks, or null if the topic has no
     * text at all. Searches outward from the comment, one level up at a time.
     */
    private static Element[] commentRange(Element span, Element content) {
        // Inside running text, such as a task step's cmd span: mark the innermost
        // inline wrapper or text block around the comment that has text of its own.
        for (Element e = span.parent(); e != null && e != content; e = e.parent()) {
            if (isTextBlock(e)) {
                if (hasOtherText(e)) return new Element[] {e, e};
                break;
            }
            if (!isInline(e)) break;
            if (hasOtherText(e)) return new Element[] {e, e};
        }
        Element parent = span.parent();
        Element current = parent != null && isTextBlock(parent) ? parent : span;
        while (current != null && current != content.parent()) {
            for (Element prev = current.previousElementSibling(); prev != null;
                    prev = prev.previousElementSibling()) {
                Element[] range = blockRange(prev);
                if (range != null) return range;
            }
            for (Element next = current.nextElementSibling(); next != null;
                    next = next.nextElementSibling()) {
                Element[] range = blockRange(next);
                if (range != null) return range;
            }
            current = current == content ? null : current.parent();
        }
        return null;
    }

    /** The first and last text blocks in {@code block}, skipping other comments and source lines. */
    private static Element[] blockRange(Element block) {
        if (block.hasClass(DRAFT_COMMENT_CLASS) || block.hasAttr("data-custom-style")) return null;
        List<Element> texts = new ArrayList<>();
        for (Element e : block.getAllElements()) {
            if (isTextBlock(e) && hasOtherText(e) && e.closest("[data-custom-style]") == null) {
                texts.add(e);
            }
        }
        return texts.isEmpty() ? null : new Element[] {texts.get(0), texts.get(texts.size() - 1)};
    }

    /** An element that pandoc reads as running text, such as a span, link, or code. */
    private static boolean isInline(Element e) {
        return !BLOCKS.contains(e.normalName()) && !TEXT_BLOCKS.contains(e.normalName())
            && !NON_INLINE.contains(e.normalName());
    }

    /** A paragraph-like element with no blocks inside it. */
    private static boolean isTextBlock(Element e) {
        if (!TEXT_BLOCKS.contains(e.normalName())) return false;
        for (Element child : e.children()) {
            if (BLOCKS.contains(child.normalName())) return false;
        }
        return true;
    }

    /** True if {@code e} has text or an image outside draft comments. */
    private static boolean hasOtherText(Element e) {
        Element copy = e.clone();
        copy.select("span." + DRAFT_COMMENT_CLASS).remove();
        return !copy.text().isBlank() || copy.selectFirst("img") != null;
    }

    /**
     * The comment date in ISO 8601, from the DITA {@code time} attribute when it holds a
     * date or date and time, otherwise the build time. Drive dates a comment without one
     * 1970-01-01.
     */
    static String commentDate(String time, Instant built) {
        String t = time == null ? "" : time.strip();
        if (!t.isEmpty()) {
            try {
                return OffsetDateTime.parse(t).toInstant().toString();
            } catch (DateTimeParseException ignored) {
                // Try the next format.
            }
            try {
                return LocalDateTime.parse(t).toInstant(ZoneOffset.UTC).toString();
            } catch (DateTimeParseException ignored) {
                // Try the next format.
            }
            try {
                return LocalDate.parse(t).atStartOfDay().toInstant(ZoneOffset.UTC).toString();
            } catch (DateTimeParseException ignored) {
                // Not a date; use the build time.
            }
        }
        return built.truncatedTo(ChronoUnit.SECONDS).toString();
    }

    /** DITA-OT gives draft content a green box; the Draft Comment style makes it yellow italics. */
    static void styleDraftContent(Element content) {
        for (Element e : content.select(".draft-comment, .required-cleanup")) {
            e.tagName("div").removeAttr("style").attr("data-custom-style", DRAFT_STYLE);
        }
    }

    /**
     * Notes get the shaded Note style and a bold label. Word and Google Docs join adjacent
     * paragraphs with the same border and shading into one box, so a thin Note Gap paragraph
     * goes between two notes in a row.
     */
    static void styleNotes(Element content) {
        for (Element title : content.select(".note__title, .hazardstatement--title")) {
            if (title.selectFirst("strong, b") == null) {
                title.html("<strong>" + title.html() + "</strong>");
            }
        }
        for (Element note : content.select("div.note")) {
            note.attr("data-custom-style", NOTE_STYLE);
            Element next = note.nextElementSibling();
            if (next != null && next.is("div.note")) {
                note.after("<div data-custom-style=\"" + NOTE_GAP_STYLE + "\"><p>&nbsp;</p></div>");
            }
        }
    }

    /**
     * Links between merged pages become in-document anchors: {@code page.html#id} becomes
     * {@code #id}, and {@code page.html} becomes the page's topic anchor. Other relative
     * links point at files that do not exist in Google Docs, so they are unwrapped.
     */
    static void rewriteLinks(Element content, Map<String, String> pageAnchors) {
        for (Element a : content.select("a[href]")) {
            String href = a.attr("href");
            String lower = href.toLowerCase(Locale.ROOT);
            if (lower.startsWith("http:") || lower.startsWith("https:")
                    || lower.startsWith("mailto:") || href.startsWith("#")) {
                continue;
            }
            int hash = href.indexOf('#');
            String file = Path.of(hash >= 0 ? href.substring(0, hash) : href)
                .getFileName().toString();
            String fragment = hash >= 0 ? href.substring(hash + 1) : "";
            String pageAnchor = pageAnchors.get(file);
            if (pageAnchor != null && !fragment.isEmpty()) {
                a.attr("href", "#" + fragment);
            } else if (pageAnchor != null && !pageAnchor.isEmpty()) {
                a.attr("href", "#" + pageAnchor);
            } else {
                a.unwrap();
            }
        }
    }

    /**
     * Inlines local images as data URIs, so the document needs no public image hosting.
     * Images wider than {@code maxWidth} points are scaled down. pandoc runs at 72 dpi, so
     * one pixel of width is one point on the page.
     */
    static void embedImages(Element content, Path baseDir, Settings settings) {
        double maxWidth = settings.imageMaxWidth();
        for (Element img : content.select("img[src]")) {
            String src = img.attr("src");
            if (src.startsWith("data:") || src.matches("(?i)^https?:.*")) continue;

            Path file = baseDir.resolve(src).normalize();
            String ext = extension(file);
            if (ext.equals("svg") && Files.isRegularFile(file)) {
                byte[] png = settings.svg() == null ? null : settings.svg().toPng(file);
                Element replacement = png == null ? null : pngImage(png, maxWidth);
                if (replacement == null) {
                    img.replaceWith(new Element("span").text("[image: " + src + "]"));
                } else {
                    // A width set in the DITA source wins over the SVG's own size.
                    double width = parseDimension(img.attr("width"));
                    double height = parseDimension(img.attr("height"));
                    if (width > 0) {
                        double natural = parseDimension(replacement.attr("width"));
                        double ratio = parseDimension(replacement.attr("height")) / natural;
                        size(replacement, width, height > 0 ? height : width * ratio, maxWidth);
                    }
                    for (String attr : List.of("alt", "id", "title")) {
                        if (img.hasAttr(attr)) replacement.attr(attr, img.attr(attr));
                    }
                    img.replaceWith(replacement);
                }
                continue;
            }
            String type = IMAGE_TYPES.get(ext);
            if (type == null || !Files.isRegularFile(file)) {
                System.err.println("WARNING: Cannot embed image " + src
                    + (type == null ? " (unsupported type)" : " (file not found)"));
                img.replaceWith(new Element("span").text("[image: " + src + "]"));
                continue;
            }
            try {
                byte[] bytes = Files.readAllBytes(file);
                img.attr("src", "data:" + type + ";base64,"
                    + Base64.getEncoder().encodeToString(bytes));
                scale(img, file, maxWidth);
            } catch (IOException e) {
                System.err.println("WARNING: Cannot read image " + file + ": " + e.getMessage());
            }
        }
    }

    private static void scale(Element img, Path file, double maxWidth) throws IOException {
        double width = parseDimension(img.attr("width"));
        double height = parseDimension(img.attr("height"));
        if (width <= 0) {
            BufferedImage image = ImageIO.read(file.toFile());
            if (image == null) return;
            width = image.getWidth();
            height = image.getHeight();
        }
        size(img, width, height, maxWidth);
    }

    /** Sets the image size in points, scaled down to {@code maxWidth}. */
    private static void size(Element img, double width, double height, double maxWidth) {
        if (width > maxWidth && maxWidth > 0) {
            if (height > 0) height = height * maxWidth / width;
            width = maxWidth;
        }
        img.attr("width", String.valueOf(Math.round(width)));
        if (height > 0) img.attr("height", String.valueOf(Math.round(height)));
    }

    private static double parseDimension(String value) {
        try {
            return value.isBlank() ? -1 : Double.parseDouble(value.replaceAll("[^0-9.]", ""));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String extension(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}

package org.dita.googledoc;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Merges the HTML5 pages that DITA-OT generates for a map into one HTML document that
 * Google Drive can import as a Google Doc. Drive's converter handles lists, nesting,
 * tables, and inline formatting; this class only shapes the HTML so the import looks right.
 */
public final class HtmlDocumentBuilder {

    /** One piece of the merged document, in map order. */
    public sealed interface Part permits Page, Heading {}

    /** A generated HTML page, nested {@code depth} levels deep in the map. */
    public record Page(Path htmlFile, int depth) implements Part {}

    /** A topichead or other title-only map entry. */
    public record Heading(String text, int depth) implements Part {}

    /**
     * Google's importer honors a single font name but falls back to Arial for a CSS font
     * list such as {@code 'Courier New', monospace}, so name exactly one font.
     */
    static final String CODE_FONT = "font-family:Roboto Mono;";
    static final String CODE_BLOCK_FONT = CODE_FONT + "font-size:9pt;";
    static final String CODE_CELL_STYLE =
        "background-color:#f3f3f3;border:1px solid #dddddd;padding:6pt;";
    static final String DRAFT_STYLE =
        "background-color:#fff299;font-style:italic;padding:2pt;";

    private static final Map<String, String> IMAGE_TYPES = Map.of(
        "png", "image/png", "jpg", "image/jpeg", "jpeg", "image/jpeg",
        "gif", "image/gif", "bmp", "image/bmp", "webp", "image/webp");

    private HtmlDocumentBuilder() {}

    public static String build(String title, List<Part> parts, double imageMaxWidth)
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

        for (Part part : parts) {
            if (part instanceof Heading h) {
                out.body().appendElement("h" + headingLevel(1, h.depth())).text(h.text());
            } else if (part instanceof Page page) {
                Element content = contents.get(page);
                clean(content, page, pageAnchors, imageMaxWidth);
                out.body().appendChild(content);
            }
        }
        return out.outerHtml();
    }

    static void clean(Element content, Page page, Map<String, String> pageAnchors,
                      double imageMaxWidth) {
        content.select("nav, header, footer, script, link, style, .related-links").remove();
        removeInlineSvg(content);
        shiftHeadings(content, page.depth());
        styleDraftContent(content);
        flattenDefinitionLists(content);
        styleCode(content);
        content.select(".note__title, .hazardstatement--title").forEach(e -> addStyle(e, "font-weight:bold;"));
        rewriteLinks(content, pageAnchors);
        embedImages(content, page.htmlFile().getParent(), imageMaxWidth);
    }

    /**
     * Google's importer drops every style in a document that contains inline SVG, so the
     * decorative hazard symbols go, and any other inline SVG becomes a placeholder.
     */
    static void removeInlineSvg(Element content) {
        content.select("svg.hazardsymbol").remove();
        for (Element svg : content.select("svg")) {
            svg.replaceWith(new Element("span").text("[SVG image]"));
        }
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
     * Code blocks become a grey one-cell table, which Google Docs keeps as a shaded box,
     * even inside a numbered step. In a table cell the importer ignores fonts set on
     * {@code <pre>} or {@code <code>} but honors a {@code <span>}, so the code font goes on a
     * span inside the {@code <pre>}, which keeps the line breaks and indentation. Inline
     * code elements become styled spans for the same reason.
     */
    static void styleCode(Element content) {
        for (Element code : content.select("code, kbd, samp, tt")) {
            if (code.closest("pre") == null) {
                code.tagName("span").attr("style", CODE_FONT);
            }
        }
        for (Element pre : content.select("pre")) {
            pre.select("code").unwrap();
            Element span = new Element("span").attr("style", CODE_BLOCK_FONT);
            span.appendChildren(new java.util.ArrayList<>(pre.childNodes()));
            pre.clearAttributes().appendChild(span);

            Element table = new Element("table").attr("style", "border-collapse:collapse;width:100%;");
            pre.replaceWith(table);
            table.appendElement("tr").appendElement("td").attr("style", CODE_CELL_STYLE)
                .appendChild(pre);
        }
    }

    /**
     * Google's importer turns {@code <dt>} into a heading that swallows its {@code <dd>}, so
     * definition lists become a bold term paragraph followed by an indented description.
     */
    static void flattenDefinitionLists(Element content) {
        for (Element dt : content.select("dl > dt, dl > dlentry > dt")) {
            Element term = new Element("p");
            term.appendElement("strong").html(dt.html());
            dt.replaceWith(term);
        }
        for (Element dd : content.select("dl > dd, dl > dlentry > dd")) {
            dd.tagName("div").attr("style", "margin-left:36pt;");
        }
        for (Element dl : content.select("dl")) {
            dl.tagName("div");
        }
    }

    /** DITA-OT gives draft content a green box; restyle it as yellow highlighted italics. */
    static void styleDraftContent(Element content) {
        for (Element e : content.select(".draft-comment, .required-cleanup")) {
            e.attr("style", DRAFT_STYLE);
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
     * Inlines local images as data URIs, so the import needs no public image hosting.
     * Images wider than {@code maxWidth} points are scaled down.
     */
    static void embedImages(Element content, Path baseDir, double maxWidth) {
        for (Element img : content.select("img[src]")) {
            String src = img.attr("src");
            if (src.startsWith("data:") || src.matches("(?i)^https?:.*")) continue;

            Path file = baseDir.resolve(src).normalize();
            String ext = extension(file);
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

    private static void addStyle(Element e, String style) {
        String existing = e.attr("style");
        e.attr("style", existing.isEmpty() ? style : existing + ";" + style);
    }
}

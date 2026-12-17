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
 * Merges the HTML5 pages that DITA-OT generates for a map into one HTML document for
 * pandoc to convert to .docx. Elements that need a Word style from the reference.docx get
 * a {@code data-custom-style} attribute, which pandoc maps to that paragraph style.
 */
public final class HtmlDocumentBuilder {

    /** One piece of the merged document, in map order. */
    public sealed interface Part permits Page, Heading {}

    /** A generated HTML page, nested {@code depth} levels deep in the map. */
    public record Page(Path htmlFile, int depth) implements Part {}

    /** A topichead or other title-only map entry. */
    public record Heading(String text, int depth) implements Part {}

    /** Paragraph styles defined in reference.docx (see scripts/make-reference-docx.py). */
    static final String DRAFT_STYLE = "Draft Comment";
    static final String NOTE_STYLE = "Note";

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
        anchorTopicHeading(content);
        shiftHeadings(content, page.depth());
        styleDraftContent(content);
        styleNotes(content);
        plainCode(content);
        rewriteLinks(content, pageAnchors);
        embedImages(content, page.htmlFile().getParent(), imageMaxWidth);
    }

    /**
     * Word can't show inline SVG, so the decorative hazard symbols go, and any other
     * inline SVG becomes a placeholder.
     */
    static void removeInlineSvg(Element content) {
        content.select("svg.hazardsymbol").remove();
        for (Element svg : content.select("svg")) {
            svg.replaceWith(new Element("span").text("[SVG image]"));
        }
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
     * style. Language classes go, so pandoc writes code blocks in the plain Source Code
     * style instead of coloring tokens.
     */
    static void plainCode(Element content) {
        content.select("kbd, samp, tt").tagName("code");
        for (Element pre : content.select("pre")) {
            pre.removeAttr("class");
            pre.select("code").removeAttr("class");
        }
    }

    /** DITA-OT gives draft content a green box; the Draft Comment style makes it yellow italics. */
    static void styleDraftContent(Element content) {
        for (Element e : content.select(".draft-comment, .required-cleanup")) {
            e.tagName("div").removeAttr("style").attr("data-custom-style", DRAFT_STYLE);
        }
    }

    /** Notes get the shaded Note style and a bold label. */
    static void styleNotes(Element content) {
        for (Element title : content.select(".note__title, .hazardstatement--title")) {
            if (title.selectFirst("strong, b") == null) {
                title.html("<strong>" + title.html() + "</strong>");
            }
        }
        for (Element note : content.select("div.note")) {
            note.attr("data-custom-style", NOTE_STYLE);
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
}

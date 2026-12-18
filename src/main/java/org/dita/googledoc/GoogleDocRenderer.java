package org.dita.googledoc;

import com.google.api.client.http.HttpRequestInitializer;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Publishes DITA-OT HTML5 output as a Google Doc. Runs after the html5 pipeline: it walks
 * the resolved map in the temp directory, merges the generated pages in map order,
 * converts the result to .docx with pandoc, and imports that through the Drive API.
 */
public class GoogleDocRenderer {

    /**
     * The input file (relative to the temp directory) and output directory from .job.xml,
     * and the source file of each temp file, keyed by its path relative to the temp directory.
     */
    public record Job(String inputFile, Path outputDir, Map<String, Path> sources) {
        public Job(String inputFile, Path outputDir) {
            this(inputFile, outputDir, Map.of());
        }

        /** The source file of {@code tempFile}, or null if .job.xml does not list it. */
        Path sourceOf(Path tempDir, Path tempFile) {
            String rel = tempDir.toAbsolutePath().normalize()
                .relativize(tempFile.toAbsolutePath().normalize()).toString().replace('\\', '/');
            return sources.get(rel);
        }
    }

    /** The build parameters, passed from build.xml as {@code name=value} arguments. */
    public record Options(String credentials, String authType, String docId, String folderId,
                          String tokenDir, double imageMaxWidth, String pandoc,
                          String highlightStyle, String rsvg, boolean banner,
                          boolean sourceLinks, String sourceUrl, List<String> filters) {

        static Options parse(Map<String, String> args) {
            return new Options(
                args.get("credentials"),
                args.getOrDefault("authType", "auto"),
                args.get("docId"),
                args.get("folderId"),
                args.get("tokenDir"),
                Double.parseDouble(args.getOrDefault("imageMaxWidth", "468")),
                args.getOrDefault("pandoc", "pandoc"),
                args.getOrDefault("highlightStyle", DocxConverter.DEFAULT_HIGHLIGHT_STYLE),
                args.getOrDefault("rsvg", "rsvg-convert"),
                yes(args.getOrDefault("banner", "yes")),
                yes(args.getOrDefault("sourceLinks", "yes")),
                args.get("sourceUrl"),
                splitFilters(args.get("filter")));
        }

        private static boolean yes(String value) {
            return !List.of("no", "false", "0", "off").contains(value.trim().toLowerCase(Locale.ROOT));
        }

        /** DITA-OT joins several --filter files with the path separator. */
        private static List<String> splitFilters(String filter) {
            if (filter == null) return List.of();
            List<String> files = new ArrayList<>();
            for (String f : filter.split(Pattern.quote(File.pathSeparator))) {
                if (!f.isBlank()) files.add(f.trim());
            }
            return files;
        }
    }

    public static void main(String[] args) {
        if (args.length < 1) {
            System.err.println("Usage: GoogleDocRenderer <tempDir> [name=value ...]");
            System.exit(1);
        }

        Map<String, String> named = new HashMap<>();
        for (int i = 1; i < args.length; i++) {
            int eq = args[i].indexOf('=');
            if (eq <= 0) continue;
            String value = args[i].substring(eq + 1);
            // Ant passes an unset property through as its literal ${name} reference.
            if (!value.isBlank() && !value.startsWith("${")) {
                named.put(args[i].substring(0, eq), value);
            }
        }

        try {
            run(Path.of(args[0]), Options.parse(named));
        } catch (Exception e) {
            System.err.println("ERROR: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }

    static void run(Path tempDir, Options options) throws IOException, GeneralSecurityException {
        Job job = readJob(tempDir);
        Path input = tempDir.resolve(job.inputFile());
        String title = parseTitle(input);
        List<HtmlDocumentBuilder.Part> parts = collectParts(tempDir, job);
        System.out.println("Merging " + parts.size() + " part(s) for: " + title);

        Path inputSource = job.sourceOf(tempDir, input);
        SourceInfo source = null;
        if (inputSource != null && (options.sourceLinks() || options.banner())) {
            source = SourceInfo.detect("git", inputSource.getParent(), options.sourceUrl());
        }
        List<HtmlDocumentBuilder.BannerLine> banner = options.banner()
            ? banner(source, inputSource, options.filters(), Instant.now())
            : List.of();
        HtmlDocumentBuilder.Settings settings = new HtmlDocumentBuilder.Settings(
            options.imageMaxWidth(), new SvgRasterizer(options.rsvg()),
            options.sourceLinks() ? source : null, banner, Instant.now());

        String html = HtmlDocumentBuilder.build(title, parts, settings);
        Path merged = tempDir.resolve("googledoc.html");
        Files.writeString(merged, html, StandardCharsets.UTF_8);
        Path docx = tempDir.resolve("googledoc.docx");
        DocxConverter.convert(options.pandoc(), merged, docx, options.highlightStyle());

        HttpRequestInitializer credential = GoogleAuthProvider.getCredential(
            options.credentials(), options.authType(), options.tokenDir());
        GoogleDocApiClient apiClient = new GoogleDocApiClient(credential);
        String resolveNote = "Replaced by a newer build"
            + (source != null && source.hasGit() ? " from commit " + source.shortCommit() : "")
            + ".";
        String docId = apiClient.importDocx(options.docId(), title, options.folderId(),
            Files.readAllBytes(docx), resolveNote);

        String docUrl = "https://docs.google.com/document/d/" + docId + "/edit";
        System.out.println("Google Doc URL: " + docUrl);

        // build.xml echoes the temp copy as a banner at the end of the build. The container
        // entrypoint prints the output copy, because the temp directory is gone by then.
        Files.writeString(tempDir.resolve("googledoc-url.txt"), docUrl);
        Files.createDirectories(job.outputDir());
        Files.writeString(job.outputDir().resolve("googledoc-url.txt"), docUrl);
    }

    private static final DateTimeFormatter BUILT_FORMAT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    /** The build banner lines: input, commit, DITAVAL filter, and build time. */
    static List<HtmlDocumentBuilder.BannerLine> banner(SourceInfo source, Path inputSource,
                                                       List<String> filters, Instant built) {
        List<HtmlDocumentBuilder.BannerLine> lines = new ArrayList<>();
        if (inputSource != null) {
            String input = source != null ? source.displayPath(inputSource)
                : inputSource.getFileName().toString();
            lines.add(new HtmlDocumentBuilder.BannerLine("Input", input));
        }

        if (source != null && source.hasGit()) {
            String suffix = source.branch() != null ? " on " + source.branch() : "";
            if (source.isDirty()) suffix += " (with uncommitted changes)";
            lines.add(new HtmlDocumentBuilder.BannerLine("Commit", source.shortCommit(),
                source.commitUrl(), suffix));
        } else {
            lines.add(new HtmlDocumentBuilder.BannerLine("Commit", "none (not in a Git repository)"));
        }

        List<String> names = new ArrayList<>();
        for (String filter : filters) {
            Path file = Path.of(filter);
            names.add(source != null && file.isAbsolute() ? source.displayPath(file) : filter);
        }
        lines.add(new HtmlDocumentBuilder.BannerLine("DITAVAL",
            names.isEmpty() ? "none" : String.join(", ", names)));
        lines.add(new HtmlDocumentBuilder.BannerLine("Built", BUILT_FORMAT.format(built)));
        return lines;
    }

    /** Reads the input file and output directory that DITA-OT recorded in .job.xml. */
    static Job readJob(Path tempDir) throws IOException {
        try {
            Element root = parseXml(tempDir.resolve(".job.xml")).getDocumentElement();
            String inputFile = null;
            String outputDir = null;
            Map<String, Path> sources = new HashMap<>();
            NodeList files = root.getElementsByTagName("file");
            for (int i = 0; i < files.getLength(); i++) {
                Element file = (Element) files.item(i);
                String src = file.getAttribute("src");
                String uri = file.getAttribute("uri");
                if (src.startsWith("file:") && !uri.isEmpty()) {
                    try {
                        sources.put(URI.create(uri).getPath(), Path.of(URI.create(src)));
                    } catch (IllegalArgumentException e) {
                        // Not a local file; it gets no source line.
                    }
                }
            }
            NodeList props = root.getElementsByTagName("property");
            for (int i = 0; i < props.getLength(); i++) {
                Element prop = (Element) props.item(i);
                String value = prop.getTextContent().trim();
                switch (prop.getAttribute("name")) {
                    case "user.input.file" -> inputFile = value;
                    case "outputdir" -> outputDir = value;
                    default -> { }
                }
            }
            if (inputFile == null || outputDir == null) {
                throw new IOException(".job.xml has no user.input.file or outputdir");
            }
            return new Job(inputFile, Path.of(outputDir), sources);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Failed to read " + tempDir.resolve(".job.xml"), e);
        }
    }

    /**
     * Lists the generated pages in map order. A topic input yields its own page. Topics
     * that a chunk merged into another page share that page, which is listed once.
     */
    static List<HtmlDocumentBuilder.Part> collectParts(Path tempDir, Job job) throws IOException {
        Path input = tempDir.resolve(job.inputFile());
        List<HtmlDocumentBuilder.Part> parts = new ArrayList<>();
        if (!isMap(input)) {
            Path page = htmlFor(tempDir, job.outputDir(), input);
            if (Files.isRegularFile(page)) {
                parts.add(new HtmlDocumentBuilder.Page(page, 0, job.sourceOf(tempDir, input)));
            }
            return parts;
        }
        try {
            Set<Path> seen = new LinkedHashSet<>();
            collect(parseXml(input).getDocumentElement(), input.getParent(), tempDir,
                job, 0, seen, parts);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Failed to parse map: " + input, e);
        }
        return parts;
    }

    private static final Set<String> TOPICREF_ELEMENTS = Set.of(
        "topicref", "topichead", "topicgroup", "chapter", "appendix", "appendices",
        "part", "preface", "notices", "dedication", "colophon", "amendments",
        "glossarylist", "glossref", "frontmatter", "backmatter", "keydef", "mapref");

    private static final Set<String> SKIPPED_ELEMENTS = Set.of(
        "title", "booktitle", "bookmeta", "topicmeta", "reltable");

    private static void collect(Element element, Path mapDir, Path tempDir, Job job,
                                int depth, Set<Path> seen,
                                List<HtmlDocumentBuilder.Part> parts) {
        NodeList children = element.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (!(children.item(i) instanceof Element el)) continue;
            String tag = el.getTagName();
            if (SKIPPED_ELEMENTS.contains(tag)) continue;
            if (!TOPICREF_ELEMENTS.contains(tag) && !el.getAttribute("class").contains(" map/topicref ")) {
                collect(el, mapDir, tempDir, job, depth, seen, parts);
                continue;
            }

            int childDepth = depth;
            String href = el.getAttribute("href");
            if (isRenderable(el, href)) {
                String file = href.contains("#") ? href.substring(0, href.indexOf('#')) : href;
                Path tempFile = mapDir.resolve(file).normalize();
                Path page = htmlFor(tempDir, job.outputDir(), tempFile);
                if (Files.isRegularFile(page) && seen.add(page)) {
                    parts.add(new HtmlDocumentBuilder.Page(page, depth,
                        job.sourceOf(tempDir, tempFile)));
                }
                childDepth = depth + 1;
            } else if (href.isEmpty()) {
                String navtitle = navtitle(el);
                if (!navtitle.isEmpty()) {
                    parts.add(new HtmlDocumentBuilder.Heading(navtitle, depth));
                    childDepth = depth + 1;
                }
            }
            collect(el, mapDir, tempDir, job, childDepth, seen, parts);
        }
    }

    private static boolean isRenderable(Element ref, String href) {
        if (href.isEmpty()) return false;
        if ("external".equals(ref.getAttribute("scope"))) return false;
        if ("resource-only".equals(ref.getAttribute("processing-role"))) return false;
        String format = ref.getAttribute("format");
        return format.isEmpty() || "dita".equals(format);
    }

    private static String navtitle(Element ref) {
        String attr = ref.getAttribute("navtitle").trim();
        if (!attr.isEmpty()) return attr;
        // Only this entry's own topicmeta; nested entries carry their own titles.
        for (Node meta = ref.getFirstChild(); meta != null; meta = meta.getNextSibling()) {
            if (meta instanceof Element m && "topicmeta".equals(m.getTagName())) {
                for (Node t = m.getFirstChild(); t != null; t = t.getNextSibling()) {
                    if (t instanceof Element e && "navtitle".equals(e.getTagName())) {
                        return e.getTextContent().trim();
                    }
                }
            }
        }
        return "";
    }

    /** The html5 output mirrors the temp directory, with .html in place of the DITA extension. */
    static Path htmlFor(Path tempDir, Path outputDir, Path tempFile) {
        String rel = tempDir.toAbsolutePath().normalize()
            .relativize(tempFile.toAbsolutePath().normalize()).toString();
        int dot = rel.lastIndexOf('.');
        String base = dot > rel.lastIndexOf('/') ? rel.substring(0, dot) : rel;
        return outputDir.resolve(base + ".html");
    }

    /** True for maps and bookmaps; false for a topic passed directly as the input. */
    static boolean isMap(Path path) throws IOException {
        try {
            Element root = parseXml(path).getDocumentElement();
            return root.getAttribute("class").contains(" map/map ")
                || "map".equals(root.getTagName()) || "bookmap".equals(root.getTagName());
        } catch (Exception e) {
            throw new IOException("Failed to parse input: " + path, e);
        }
    }

    /** The map's mainbooktitle or title, or the topic's title, or the file name. */
    static String parseTitle(Path path) throws IOException {
        try {
            Element root = parseXml(path).getDocumentElement();
            for (String tag : List.of("mainbooktitle", "title")) {
                Element title = firstDescendant(root, tag);
                if (title != null && !title.getTextContent().isBlank()) {
                    return title.getTextContent().trim().replaceAll("\\s+", " ");
                }
            }
            return path.getFileName().toString().replaceFirst("\\.[^.]+$", "");
        } catch (Exception e) {
            throw new IOException("Failed to parse: " + path, e);
        }
    }

    private static Element firstDescendant(Element root, String tag) {
        NodeList list = root.getElementsByTagName(tag);
        for (int i = 0; i < list.getLength(); i++) {
            Node parent = list.item(i).getParentNode();
            // Skip titles inside topicmeta or nested topics; use the root's own title.
            if (parent == root || (parent instanceof Element p
                    && ("booktitle".equals(p.getTagName())))) {
                return (Element) list.item(i);
            }
        }
        return null;
    }

    private static Document parseXml(Path path) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(false);
        factory.setFeature(
            "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        return factory.newDocumentBuilder().parse(new InputSource(path.toUri().toString()));
    }
}

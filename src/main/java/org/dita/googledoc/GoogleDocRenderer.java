package org.dita.googledoc;

import com.google.api.client.http.HttpRequestInitializer;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Publishes DITA-OT HTML5 output as a Google Doc. Runs after the html5 pipeline: it walks
 * the resolved map in the temp directory, merges the generated pages in map order,
 * converts the result to .docx with pandoc, and imports that through the Drive API.
 */
public class GoogleDocRenderer {

    /** The input file (relative to the temp directory) and output directory from .job.xml. */
    public record Job(String inputFile, Path outputDir) {}

    public static void main(String[] args) {
        if (args.length < 1) {
            System.err.println(
                "Usage: GoogleDocRenderer <tempDir> [credentials] [authType] " +
                "[docId] [folderId] [tokenDir] [imageMaxWidth] [pandoc]");
            System.exit(1);
        }

        Path tempDir = Path.of(args[0]);
        String credentialsPath = arg(args, 1, null);
        String authType = arg(args, 2, "auto");
        String docId = arg(args, 3, null);
        String folderId = arg(args, 4, null);
        String tokenDir = arg(args, 5, null);
        double imageMaxWidth = Double.parseDouble(arg(args, 6, "468"));
        String pandoc = arg(args, 7, "pandoc");

        try {
            run(tempDir, credentialsPath, authType, docId, folderId, tokenDir, imageMaxWidth,
                pandoc);
        } catch (Exception e) {
            System.err.println("ERROR: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static String arg(String[] args, int i, String fallback) {
        return args.length > i && !args[i].isBlank() ? args[i] : fallback;
    }

    static void run(Path tempDir, String credentialsPath, String authType, String docId,
                    String folderId, String tokenDir, double imageMaxWidth, String pandoc)
            throws IOException, GeneralSecurityException {

        Job job = readJob(tempDir);
        Path input = tempDir.resolve(job.inputFile());
        String title = parseTitle(input);
        List<HtmlDocumentBuilder.Part> parts = collectParts(tempDir, job);
        System.out.println("Merging " + parts.size() + " part(s) for: " + title);

        String html = HtmlDocumentBuilder.build(title, parts, imageMaxWidth);
        Path merged = tempDir.resolve("googledoc.html");
        Files.writeString(merged, html, StandardCharsets.UTF_8);
        Path docx = tempDir.resolve("googledoc.docx");
        DocxConverter.convert(pandoc, merged, docx);

        HttpRequestInitializer credential =
            GoogleAuthProvider.getCredential(credentialsPath, authType, tokenDir);
        GoogleDocApiClient apiClient = new GoogleDocApiClient(credential);
        docId = apiClient.importDocx(docId, title, folderId, Files.readAllBytes(docx));

        String docUrl = "https://docs.google.com/document/d/" + docId + "/edit";
        System.out.println("Google Doc URL: " + docUrl);

        // build.xml echoes the temp copy as a banner at the end of the build. The container
        // entrypoint prints the output copy, because the temp directory is gone by then.
        Files.writeString(tempDir.resolve("googledoc-url.txt"), docUrl);
        Files.createDirectories(job.outputDir());
        Files.writeString(job.outputDir().resolve("googledoc-url.txt"), docUrl);
    }

    /** Reads the input file and output directory that DITA-OT recorded in .job.xml. */
    static Job readJob(Path tempDir) throws IOException {
        try {
            Element root = parseXml(tempDir.resolve(".job.xml")).getDocumentElement();
            String inputFile = null;
            String outputDir = null;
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
            return new Job(inputFile, Path.of(outputDir));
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
            if (Files.isRegularFile(page)) parts.add(new HtmlDocumentBuilder.Page(page, 0));
            return parts;
        }
        try {
            Set<Path> seen = new LinkedHashSet<>();
            collect(parseXml(input).getDocumentElement(), input.getParent(), tempDir,
                job.outputDir(), 0, seen, parts);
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

    private static void collect(Element element, Path mapDir, Path tempDir, Path outputDir,
                                int depth, Set<Path> seen,
                                List<HtmlDocumentBuilder.Part> parts) {
        NodeList children = element.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (!(children.item(i) instanceof Element el)) continue;
            String tag = el.getTagName();
            if (SKIPPED_ELEMENTS.contains(tag)) continue;
            if (!TOPICREF_ELEMENTS.contains(tag) && !el.getAttribute("class").contains(" map/topicref ")) {
                collect(el, mapDir, tempDir, outputDir, depth, seen, parts);
                continue;
            }

            int childDepth = depth;
            String href = el.getAttribute("href");
            if (isRenderable(el, href)) {
                String file = href.contains("#") ? href.substring(0, href.indexOf('#')) : href;
                Path page = htmlFor(tempDir, outputDir, mapDir.resolve(file).normalize());
                if (Files.isRegularFile(page) && seen.add(page)) {
                    parts.add(new HtmlDocumentBuilder.Page(page, depth));
                }
                childDepth = depth + 1;
            } else if (href.isEmpty()) {
                String navtitle = navtitle(el);
                if (!navtitle.isEmpty()) {
                    parts.add(new HtmlDocumentBuilder.Heading(navtitle, depth));
                    childDepth = depth + 1;
                }
            }
            collect(el, mapDir, tempDir, outputDir, childDepth, seen, parts);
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

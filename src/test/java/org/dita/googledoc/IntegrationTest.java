package org.dita.googledoc;

import com.google.api.services.docs.v1.model.Request;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.net.URL;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class IntegrationTest {

    private GoogleDocStyleMapper styleMapper;
    private DitaToGoogleDocMapper mapper;

    @BeforeEach
    void setUp() {
        styleMapper = new GoogleDocStyleMapper();
        mapper = new DitaToGoogleDocMapper(styleMapper, null);
    }

    @Test
    void fullMapProcessing_generatesRequests() throws Exception {
        URL mapUrl = getClass().getResource("/sample/sample.ditamap");
        assertNotNull(mapUrl, "sample.ditamap not found on classpath");

        String mapPath = Path.of(mapUrl.toURI()).toString();
        String mapTitle = GoogleDocRenderer.parseMapTitle(mapPath);
        List<GoogleDocRenderer.TopicRef> refs = GoogleDocRenderer.parseTopicRefs(mapPath);

        assertEquals("Sample Google Doc Output", mapTitle);
        assertEquals(4, refs.size());
        assertEquals("intro.dita", refs.get(0).href());
        assertEquals(0, refs.get(0).depth());
        assertEquals("features.dita", refs.get(1).href());
        assertEquals(1, refs.get(1).depth());
        assertEquals("task-demo.dita", refs.get(2).href());
        assertEquals(0, refs.get(2).depth());
        assertEquals("elements-demo.dita", refs.get(3).href());
        assertEquals(0, refs.get(3).depth());

        List<Request> allRequests = new ArrayList<>();
        String mapDir = Path.of(mapPath).getParent().toString();

        for (GoogleDocRenderer.TopicRef ref : refs) {
            String topicPath = Path.of(mapDir, ref.href()).toString();
            org.w3c.dom.Document topicDoc = noDtdFactory().newDocumentBuilder()
                .parse(new org.xml.sax.InputSource(topicPath));
            allRequests.addAll(mapper.mapTopic(topicDoc, ref.depth()));
        }

        assertFalse(allRequests.isEmpty());
        assertTrue(allRequests.size() > 20,
            "Expected >20 requests for sample content, got " + allRequests.size());

        assertTrue(allRequests.stream().anyMatch(r ->
            r.getInsertText() != null &&
            r.getInsertText().getText().contains("Introduction")));

        assertTrue(allRequests.stream().anyMatch(r ->
            r.getInsertText() != null &&
            r.getInsertText().getText().contains("Features")));

        assertTrue(allRequests.stream().anyMatch(r ->
            r.getInsertTable() != null));

        assertTrue(allRequests.stream().anyMatch(r ->
            r.getCreateParagraphBullets() != null));

        assertTrue(allRequests.stream().anyMatch(r ->
            r.getUpdateTextStyle() != null &&
            r.getUpdateTextStyle().getTextStyle().getLink() != null));
    }

    @Test
    void bookmapProcessing_collectsPartAndAppendixRefs() throws Exception {
        URL mapUrl = getClass().getResource("/sample/sample-bookmap.ditamap");
        assertNotNull(mapUrl, "sample-bookmap.ditamap not found on classpath");

        String mapPath = Path.of(mapUrl.toURI()).toString();
        String mapTitle = GoogleDocRenderer.parseMapTitle(mapPath);
        List<GoogleDocRenderer.TopicRef> refs = GoogleDocRenderer.parseTopicRefs(mapPath);

        assertEquals("Sample Bookmap", mapTitle);
        assertEquals(5, refs.size());

        assertEquals("intro.dita", refs.get(0).href());
        assertEquals(0, refs.get(0).depth(), "preface inside frontmatter container");

        assertEquals("task-demo.dita", refs.get(1).href());
        assertEquals(0, refs.get(1).depth(), "chapter at top level");

        assertEquals("intro.dita", refs.get(2).href());
        assertEquals(0, refs.get(2).depth(), "part at top level");

        assertEquals("features.dita", refs.get(3).href());
        assertEquals(1, refs.get(3).depth(), "chapter inside part");

        assertEquals("elements-demo.dita", refs.get(4).href());
        assertEquals(0, refs.get(4).depth(), "appendix at top level");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "GOOGLE_CREDENTIALS_PATH", matches = ".+")
    void liveGoogleDocsCreation() throws Exception {
        String credentialsPath = System.getenv("GOOGLE_CREDENTIALS_PATH");
        String authType = System.getenv().getOrDefault("GOOGLE_AUTH_TYPE", "service");
        String folderId = System.getenv("GOOGLE_FOLDER_ID");

        URL mapUrl = getClass().getResource("/sample/sample.ditamap");
        String mapPath = Path.of(mapUrl.toURI()).toString();
        String mapDir = Path.of(mapPath).getParent().toString();

        GoogleDocRenderer.run(
            mapDir, mapPath, credentialsPath, authType,
            null, folderId, null, 468.0);
    }

    /** Samples declare DITA DOCTYPEs; skip loading the DTDs, as the renderer does. */
    private static javax.xml.parsers.DocumentBuilderFactory noDtdFactory() throws Exception {
        var factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
        factory.setFeature(
            "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        return factory;
    }

    @Test
    void isMap_distinguishesMapsFromTopics() throws Exception {
        String dir = Path.of(getClass().getResource("/sample/sample.ditamap").toURI())
            .getParent().toString();
        assertTrue(GoogleDocRenderer.isMap(Path.of(dir, "sample.ditamap").toString()));
        assertTrue(GoogleDocRenderer.isMap(Path.of(dir, "sample-bookmap.ditamap").toString()));
        assertFalse(GoogleDocRenderer.isMap(Path.of(dir, "intro.dita").toString()));
        assertFalse(GoogleDocRenderer.isMap(Path.of(dir, "task-demo.dita").toString()));
    }
}

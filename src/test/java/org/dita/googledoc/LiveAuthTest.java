package org.dita.googledoc;

import com.google.api.client.http.HttpRequestInitializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Creates a real Google Doc. Opt in with GOOGLEDOC_LIVE_TESTS=true. */
@EnabledIfEnvironmentVariable(named = "GOOGLEDOC_LIVE_TESTS", matches = "true")
class LiveAuthTest {

    @Test
    void autoAuth_importsDocx(@TempDir Path dir) throws Exception {
        Path html = Files.writeString(dir.resolve("live.html"),
            "<html><body><h1>Live test</h1><ol><li>One</li><li>Two</li></ol></body></html>");
        Path docx = dir.resolve("live.docx");
        DocxConverter.convert("pandoc", html, docx);

        HttpRequestInitializer credential = GoogleAuthProvider.getCredential(null, "auto", null);
        GoogleDocApiClient client = new GoogleDocApiClient(credential);
        String docId = client.importDocx(null, "DITA Plugin Live Test (delete me)", null,
            Files.readAllBytes(docx), "Replaced by a newer build.");
        assertNotNull(docId);
        assertFalse(docId.isEmpty());
        System.out.println("LIVE TEST: https://docs.google.com/document/d/" + docId + "/edit");
    }
}

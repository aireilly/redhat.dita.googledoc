package org.dita.googledoc;

import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.http.ByteArrayContent;
import com.google.api.client.http.HttpRequestInitializer;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.services.drive.Drive;
import com.google.api.services.drive.model.File;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Set;

/** Imports a .docx into Google Docs through the Drive API, which converts it on upload. */
public class GoogleDocApiClient {

    static final String GOOGLE_DOC_MIME = "application/vnd.google-apps.document";
    static final String DOCX_MIME =
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final String APP_NAME = "DITA-OT-GoogleDoc-Plugin";
    /** Six tries 2, 4, 8, 16, and 32 seconds apart outlast Drive's per-minute quota. */
    private static final int MAX_RETRIES = 6;
    private static final long INITIAL_BACKOFF_MS = 2000;

    /** The 403 reasons Drive gives for a quota, which clears within a minute. */
    private static final Set<String> RATE_LIMIT_REASONS =
        Set.of("rateLimitExceeded", "userRateLimitExceeded");

    private final Drive driveService;

    public GoogleDocApiClient(HttpRequestInitializer credential) {
        try {
            this.driveService = new Drive.Builder(
                    GoogleNetHttpTransport.newTrustedTransport(),
                    GsonFactory.getDefaultInstance(),
                    credential)
                .setApplicationName(APP_NAME)
                .build();
        } catch (GeneralSecurityException | IOException e) {
            throw new RuntimeException("Failed to initialize the Google Drive client", e);
        }
    }

    /**
     * Imports {@code docx} as a Google Doc. With a {@code docId}, replaces that document's
     * content and keeps its URL; otherwise creates a new document. Returns the document ID.
     */
    public String importDocx(String docId, String title, String folderId, byte[] docx)
            throws IOException {
        ByteArrayContent media = new ByteArrayContent(DOCX_MIME, docx);

        if (docId != null && !docId.isBlank()) {
            System.out.println("Replacing the content of document " + docId);
            withRetry(() -> driveService.files().update(docId, new File(), media)
                .setFields("id").execute());
            return docId;
        }

        File metadata = new File().setName(title).setMimeType(GOOGLE_DOC_MIME);
        if (folderId != null && !folderId.isBlank()) {
            metadata.setParents(List.of(folderId));
        }
        File created = withRetry(() -> driveService.files().create(metadata, media)
            .setFields("id").execute());
        System.out.println("Created document " + created.getId());
        return created.getId();
    }

    private interface Call<T> {
        T execute() throws IOException;
    }

    private static <T> T withRetry(Call<T> call) throws IOException {
        long backoff = INITIAL_BACKOFF_MS;
        for (int attempt = 1; ; attempt++) {
            try {
                return call.execute();
            } catch (GoogleJsonResponseException e) {
                if (isRetryable(e.getStatusCode(), reason(e)) && attempt < MAX_RETRIES) {
                    System.out.println("Drive returned " + e.getStatusCode()
                        + (reason(e) != null ? " (" + reason(e) + ")" : "")
                        + ". Retrying in " + backoff / 1000 + " s.");
                    try {
                        Thread.sleep(backoff);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Interrupted during retry backoff", ie);
                    }
                    backoff *= 2;
                } else {
                    throw e;
                }
            }
        }
    }

    /**
     * True for errors that clear on their own: 429, 5xx, and the 403 that Drive returns
     * when a per-minute quota runs out. The gcloud CLI's OAuth client shares one quota
     * among all gcloud users, so that 403 can happen on any run.
     */
    static boolean isRetryable(int status, String reason) {
        return status == 429 || status >= 500
            || (status == 403 && reason != null && RATE_LIMIT_REASONS.contains(reason));
    }

    private static String reason(GoogleJsonResponseException e) {
        if (e.getDetails() == null || e.getDetails().getErrors() == null
                || e.getDetails().getErrors().isEmpty()) {
            return null;
        }
        return e.getDetails().getErrors().get(0).getReason();
    }
}

package org.dita.googledoc;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * Converts the merged HTML to .docx with pandoc, styled by the bundled reference.docx.
 * Drive imports a .docx of any realistic size, while its HTML import fails with a bare
 * 500 error at a few hundred KB.
 */
public final class DocxConverter {

    static final String REFERENCE_DOCX = "reference.docx";

    private DocxConverter() {}

    /** Converts {@code html} to {@code docx}, running the pandoc executable {@code pandoc}. */
    public static void convert(String pandoc, Path html, Path docx) throws IOException {
        Path reference = html.resolveSibling("googledoc-" + REFERENCE_DOCX);
        try (InputStream in = DocxConverter.class.getResourceAsStream(REFERENCE_DOCX)) {
            if (in == null) throw new IOException(REFERENCE_DOCX + " is missing from the plugin jar");
            Files.copy(in, reference, StandardCopyOption.REPLACE_EXISTING);
        }

        List<String> command = command(pandoc, html, docx, reference);
        Process process;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException e) {
            throw new IOException("Cannot run pandoc (" + pandoc + "). Install pandoc 3 or set "
                + "googledoc.pandoc to its path. The container image includes it.", e);
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit;
        try {
            exit = process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting for pandoc", e);
        }
        if (exit != 0) {
            throw new IOException("pandoc failed with exit code " + exit + ":\n" + output.strip());
        }
    }

    static List<String> command(String pandoc, Path html, Path docx, Path reference) {
        return List.of(pandoc,
            "--from=html", "--to=docx",
            "--reference-doc=" + reference,
            // One pixel of image width is one point, so googledoc.image.max.width is in points.
            "--dpi=72",
            "--output=" + docx,
            html.toString());
    }
}

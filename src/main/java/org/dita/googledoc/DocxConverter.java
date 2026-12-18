package org.dita.googledoc;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Converts the merged HTML to .docx with pandoc, styled by the bundled reference.docx.
 * Drive imports a .docx of any realistic size, while its HTML import fails with a bare
 * 500 error at a few hundred KB.
 */
public final class DocxConverter {

    static final String REFERENCE_DOCX = "reference.docx";

    private DocxConverter() {}

    /** pandoc's default highlighting style for code blocks with a language. */
    static final String DEFAULT_HIGHLIGHT_STYLE = "pygments";

    /** Converts {@code html} to {@code docx} with the default highlighting style. */
    public static void convert(String pandoc, Path html, Path docx) throws IOException {
        convert(pandoc, html, docx, DEFAULT_HIGHLIGHT_STYLE);
    }

    /**
     * Converts {@code html} to {@code docx}, running the pandoc executable {@code pandoc}.
     * Code blocks with a language get {@code highlightStyle} token colors, for example
     * {@code pygments} or {@code tango}. {@code none} turns highlighting off.
     */
    public static void convert(String pandoc, Path html, Path docx, String highlightStyle)
            throws IOException {
        Path reference = html.resolveSibling("googledoc-" + REFERENCE_DOCX);
        try (InputStream in = DocxConverter.class.getResourceAsStream(REFERENCE_DOCX)) {
            if (in == null) throw new IOException(REFERENCE_DOCX + " is missing from the plugin jar");
            Files.copy(in, reference, StandardCopyOption.REPLACE_EXISTING);
        }

        List<String> command = command(pandoc, html, docx, reference, highlightStyle,
            hasSyntaxHighlightingOption(pandoc));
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

    static List<String> command(String pandoc, Path html, Path docx, Path reference,
                                String highlightStyle, boolean syntaxHighlightingOption) {
        String style = highlightStyle == null || highlightStyle.isBlank()
            ? DEFAULT_HIGHLIGHT_STYLE : highlightStyle;
        String highlight;
        if (syntaxHighlightingOption) {
            highlight = "--syntax-highlighting=" + style;
        } else {
            highlight = style.equals("none") ? "--no-highlight" : "--highlight-style=" + style;
        }
        return List.of(pandoc,
            "--from=html", "--to=docx",
            "--reference-doc=" + reference,
            highlight,
            // One pixel of image width is one point, so googledoc.image.max.width is in points.
            "--dpi=72",
            "--output=" + docx,
            html.toString());
    }

    /**
     * pandoc 3.8 replaced {@code --highlight-style} with {@code --syntax-highlighting}.
     * Older versions only know the old option, and newer ones warn about it.
     */
    static boolean hasSyntaxHighlightingOption(String pandoc) {
        try {
            Process process = new ProcessBuilder(pandoc, "--version").redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            process.waitFor();
            return supportsSyntaxHighlighting(output);
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** True if {@code pandoc --version} output names version 3.8 or later. */
    static boolean supportsSyntaxHighlighting(String versionOutput) {
        Matcher m = Pattern.compile("pandoc(?:\\.exe)? (\\d+)\\.(\\d+)").matcher(versionOutput);
        if (!m.find()) return false;
        int major = Integer.parseInt(m.group(1));
        int minor = Integer.parseInt(m.group(2));
        return major > 3 || (major == 3 && minor >= 8);
    }
}

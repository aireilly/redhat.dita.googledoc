package org.dita.googledoc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Converts SVG to PNG with {@code rsvg-convert}, because Google Docs cannot display SVG.
 * The PNG renders at twice the SVG's size, so it stays sharp when the document shows it at
 * its natural size.
 */
public class SvgRasterizer {

    /** The PNG renders at this multiple of the SVG's size. */
    static final int ZOOM = 2;

    private final String command;
    private boolean warned;

    public SvgRasterizer(String command) {
        this.command = command == null || command.isBlank() ? "rsvg-convert" : command;
    }

    /** Converts {@code svg} to PNG bytes, or returns null and prints a warning. */
    public byte[] toPng(Path svg) {
        Path png = null;
        try {
            png = Files.createTempFile("googledoc-", ".png");
            Process process;
            try {
                process = new ProcessBuilder(List.of(command, "--zoom=" + ZOOM, "--format=png",
                    "--output=" + png, svg.toString())).redirectErrorStream(true).start();
            } catch (IOException e) {
                if (!warned) {
                    System.err.println("WARNING: Cannot run " + command + " to convert SVG images "
                        + "to PNG. Install librsvg or set googledoc.rsvg to its path. SVG images "
                        + "become placeholders.");
                    warned = true;
                }
                return null;
            }
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                System.err.println("WARNING: " + command + " timed out on " + svg);
                return null;
            }
            if (process.exitValue() != 0 || Files.size(png) == 0) {
                System.err.println("WARNING: Cannot convert " + svg + " to PNG: " + output.strip());
                return null;
            }
            return Files.readAllBytes(png);
        } catch (IOException e) {
            System.err.println("WARNING: Cannot convert " + svg + " to PNG: " + e.getMessage());
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            if (png != null) {
                try {
                    Files.deleteIfExists(png);
                } catch (IOException ignored) {
                    // A leftover temp file is harmless.
                }
            }
        }
    }

    /** Writes {@code svgMarkup} to a temp file and converts it, or returns null. */
    public byte[] toPng(String svgMarkup) {
        Path svg = null;
        try {
            svg = Files.createTempFile("googledoc-", ".svg");
            Files.writeString(svg, svgMarkup, StandardCharsets.UTF_8);
            return toPng(svg);
        } catch (IOException e) {
            System.err.println("WARNING: Cannot write inline SVG: " + e.getMessage());
            return null;
        } finally {
            if (svg != null) {
                try {
                    Files.deleteIfExists(svg);
                } catch (IOException ignored) {
                    // A leftover temp file is harmless.
                }
            }
        }
    }
}

package org.dita.googledoc;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class SvgRasterizerTest {

    private static final String SVG = """
        <svg xmlns="http://www.w3.org/2000/svg" width="100" height="40" viewBox="0 0 100 40">
          <rect width="100" height="40" fill="red"/></svg>""";

    @Test
    void toPng_returnsNullWhenTheConverterIsMissing(@TempDir Path dir) throws Exception {
        Path svg = Files.writeString(dir.resolve("a.svg"), SVG);
        SvgRasterizer rasterizer = new SvgRasterizer(dir.resolve("no-rsvg").toString());
        assertNull(rasterizer.toPng(svg));
        assertNull(rasterizer.toPng(SVG));
    }

    @Test
    void toPng_returnsNullWhenTheConverterFails(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue(Files.isExecutable(Path.of("/bin/false")), "no /bin/false");
        Path svg = Files.writeString(dir.resolve("a.svg"), SVG);
        assertNull(new SvgRasterizer("/bin/false").toPng(svg));
    }

    @Test
    void toPng_rendersAtTwiceTheSize() throws Exception {
        Assumptions.assumeTrue(installed(), "rsvg-convert is not installed");
        byte[] png = new SvgRasterizer("rsvg-convert").toPng(SVG);
        assertNotNull(png);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
        assertEquals(200, image.getWidth());
        assertEquals(80, image.getHeight());
    }

    private static boolean installed() {
        try {
            return new ProcessBuilder("rsvg-convert", "--version").start().waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}

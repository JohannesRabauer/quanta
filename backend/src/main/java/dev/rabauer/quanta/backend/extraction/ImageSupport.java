package dev.rabauer.quanta.backend.extraction;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.function.Function;

/** Image loading, downscaling and encoding for the vision model. */
public final class ImageSupport {

    private ImageSupport() {
    }

    /**
     * Reads the pages of an image file one at a time and maps each with {@code pageMapper}.
     * Multi-page TIFFs yield every page; other formats only their first image.
     */
    public static <T> List<T> mapPages(Path file, Function<BufferedImage, T> pageMapper) throws IOException {
        try (ImageInputStream in = ImageIO.createImageInputStream(file.toFile())) {
            Iterator<ImageReader> readers = in == null ? null : ImageIO.getImageReaders(in);
            if (readers == null || !readers.hasNext()) {
                throw new IOException("No image reader for " + file.getFileName());
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in);
                boolean tiff = ExtractionRules.extension(file).startsWith("tif");
                int pages = tiff ? reader.getNumImages(true) : 1;
                List<T> result = new ArrayList<>(pages);
                for (int i = 0; i < pages; i++) {
                    result.add(pageMapper.apply(reader.read(i)));
                }
                return result;
            } finally {
                reader.dispose();
            }
        }
    }

    /** Scales down so the longer edge is at most {@code maxEdge}; always returns an opaque RGB image. */
    public static BufferedImage downscale(BufferedImage source, int maxEdge) {
        int w = source.getWidth();
        int h = source.getHeight();
        double scale = Math.min(1.0, (double) maxEdge / Math.max(w, h));
        int nw = Math.max(1, (int) Math.round(w * scale));
        int nh = Math.max(1, (int) Math.round(h * scale));
        if (scale == 1.0 && source.getType() == BufferedImage.TYPE_INT_RGB) {
            return source;
        }
        BufferedImage target = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
        var g = target.createGraphics();
        try {
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, nw, nh);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(source, 0, 0, nw, nh, null);
        } finally {
            g.dispose();
        }
        return target;
    }

    public static String toBase64Png(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", out)) {
            throw new IOException("PNG encoding failed");
        }
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }
}

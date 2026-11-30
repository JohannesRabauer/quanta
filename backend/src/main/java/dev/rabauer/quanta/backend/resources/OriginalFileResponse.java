package dev.rabauer.quanta.backend.resources;

import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Builds the response for {@code GET /files/original}. Documents that browsers render safely (PDF, images, plain
 * text) are served inline; anything that could run script in the app's origin (HTML, SVG, XML) is served as plain
 * text, everything unknown as a download, and everything except PDFs gets a sandboxing CSP.
 */
final class OriginalFileResponse {

    static final String TEXT = "text/plain;charset=UTF-8";
    static final String PDF = "application/pdf";

    private static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("pdf", PDF),
            Map.entry("jpg", "image/jpeg"), Map.entry("jpeg", "image/jpeg"),
            Map.entry("png", "image/png"), Map.entry("gif", "image/gif"),
            Map.entry("webp", "image/webp"), Map.entry("bmp", "image/bmp"),
            Map.entry("tif", "image/tiff"), Map.entry("tiff", "image/tiff"),
            Map.entry("txt", TEXT), Map.entry("md", TEXT), Map.entry("csv", TEXT), Map.entry("json", TEXT),
            Map.entry("html", TEXT), Map.entry("htm", TEXT), Map.entry("xml", TEXT), Map.entry("svg", TEXT));

    private static final Set<String> INLINE = Set.of(PDF, "image/jpeg", "image/png", "image/gif", "image/webp",
            "image/bmp", "image/tiff", TEXT);

    private OriginalFileResponse() {
    }

    static String contentType(String fileName) {
        int dot = fileName.lastIndexOf('.');
        String ext = dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        return TYPES.getOrDefault(ext, MediaType.APPLICATION_OCTET_STREAM);
    }

    static Response of(Path file) {
        String fileName = file.getFileName().toString();
        String type = contentType(fileName);
        String disposition = INLINE.contains(type) ? "inline" : "attachment";
        String encodedName = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
        Response.ResponseBuilder builder = Response.ok(file.toFile(), type)
                .header("Content-Disposition", disposition + "; filename*=UTF-8''" + encodedName)
                .header("X-Content-Type-Options", "nosniff")
                .header("Cache-Control", "private, no-store");
        if (!PDF.equals(type)) {
            // Chrome's PDF viewer refuses to run in a sandboxed document, so PDFs are the only exception.
            builder.header("Content-Security-Policy", "sandbox; default-src 'none'; img-src 'self'; style-src 'unsafe-inline'");
        }
        try {
            builder.header("Content-Length", Files.size(file));
        } catch (IOException ignored) {
            // the length is optional
        }
        return builder.build();
    }
}

package io.quarkiverse.mcp.server.skills.runtime;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Maps file name extensions to MIME types and decides whether a file is textual.
 */
final class MimeTypes {

    private static final Map<String, String> BY_EXTENSION = Map.ofEntries(
            Map.entry("avif", "image/avif"),
            Map.entry("css", "text/css"),
            Map.entry("csv", "text/csv"),
            Map.entry("gif", "image/gif"),
            Map.entry("htm", "text/html"),
            Map.entry("html", "text/html"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("js", "text/javascript"),
            Map.entry("json", "application/json"),
            Map.entry("md", "text/markdown"),
            Map.entry("pdf", "application/pdf"),
            Map.entry("png", "image/png"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("txt", "text/plain"),
            Map.entry("webp", "image/webp"),
            Map.entry("xml", "application/xml"),
            Map.entry("yaml", "application/yaml"),
            Map.entry("yml", "application/yaml"));

    /**
     * MIME types that denote textual content but do not start with {@code text/}.
     */
    private static final Set<String> TEXTUAL = Set.of("application/json", "application/xml", "application/yaml",
            "image/svg+xml", "text/javascript");

    private static final String DEFAULT_MIME_TYPE = "application/octet-stream";

    private MimeTypes() {
    }

    static String of(String path) {
        int lastDot = path.lastIndexOf('.');
        if (lastDot >= 0 && lastDot < path.length() - 1) {
            return BY_EXTENSION.getOrDefault(path.substring(lastDot + 1).toLowerCase(Locale.ROOT), DEFAULT_MIME_TYPE);
        }
        return DEFAULT_MIME_TYPE;
    }

    static boolean isTextual(String mimeType) {
        return mimeType != null && (mimeType.startsWith("text/") || TEXTUAL.contains(mimeType));
    }

}

package io.quarkiverse.mcp.server.skills.runtime;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Maps file names to MIME types and decides whether a file is textual.
 * <p>
 * The type is always derived from the name, never from the content: the same file must resolve to the same type
 * whether it comes from the classpath, from a filesystem root directory that is rescanned periodically, or from a
 * content supplier that has not been invoked yet.
 * <p>
 * A skill is mostly documentation and scripts, so an unrecognized name is more likely to be text than not. The
 * mapping is therefore biased towards the file types a skill actually ships; a file that is not recognized is still
 * served as a base64-encoded blob.
 */
final class MimeTypes {

    private static final Map<String, String> BY_EXTENSION = Map.ofEntries(
            // Markup and data
            Map.entry("adoc", "text/plain"),
            Map.entry("css", "text/css"),
            Map.entry("csv", "text/csv"),
            Map.entry("htm", "text/html"),
            Map.entry("html", "text/html"),
            Map.entry("json", "application/json"),
            Map.entry("md", "text/markdown"),
            Map.entry("rst", "text/plain"),
            Map.entry("toml", "application/toml"),
            Map.entry("tsv", "text/tab-separated-values"),
            Map.entry("txt", "text/plain"),
            Map.entry("xml", "application/xml"),
            Map.entry("yaml", "application/yaml"),
            Map.entry("yml", "application/yaml"),
            // Scripts and sources
            Map.entry("bash", "text/x-shellscript"),
            Map.entry("bat", "text/plain"),
            Map.entry("c", "text/x-c"),
            Map.entry("cc", "text/x-c++"),
            Map.entry("cmd", "text/plain"),
            Map.entry("cpp", "text/x-c++"),
            Map.entry("go", "text/x-go"),
            Map.entry("h", "text/x-c"),
            Map.entry("hpp", "text/x-c++"),
            Map.entry("java", "text/x-java"),
            Map.entry("js", "text/javascript"),
            Map.entry("jsx", "text/javascript"),
            Map.entry("kt", "text/x-kotlin"),
            Map.entry("lua", "text/x-lua"),
            Map.entry("mjs", "text/javascript"),
            Map.entry("php", "text/x-php"),
            Map.entry("pl", "text/x-perl"),
            Map.entry("ps1", "text/plain"),
            Map.entry("py", "text/x-python"),
            Map.entry("r", "text/x-r"),
            Map.entry("rb", "text/x-ruby"),
            Map.entry("rs", "text/x-rust"),
            Map.entry("scala", "text/x-scala"),
            Map.entry("sh", "text/x-shellscript"),
            Map.entry("sql", "text/x-sql"),
            Map.entry("swift", "text/x-swift"),
            Map.entry("ts", "text/x-typescript"),
            Map.entry("tsx", "text/x-typescript"),
            Map.entry("zsh", "text/x-shellscript"),
            // Configuration and output
            Map.entry("cfg", "text/plain"),
            Map.entry("conf", "text/plain"),
            Map.entry("diff", "text/x-diff"),
            Map.entry("env", "text/plain"),
            Map.entry("gradle", "text/plain"),
            Map.entry("ini", "text/plain"),
            Map.entry("log", "text/plain"),
            Map.entry("mk", "text/plain"),
            Map.entry("patch", "text/x-diff"),
            Map.entry("properties", "text/plain"),
            Map.entry("tf", "text/plain"),
            // Binary
            Map.entry("avif", "image/avif"),
            Map.entry("gif", "image/gif"),
            Map.entry("ico", "image/x-icon"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("pdf", "application/pdf"),
            Map.entry("png", "image/png"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("webp", "image/webp"),
            Map.entry("zip", "application/zip"));

    /**
     * Well-known file names that carry no extension. The name is matched in lower case, and also against the part
     * that precedes the first dot, so that {@code Dockerfile.dev} is recognized as well.
     */
    private static final Map<String, String> BY_NAME = Map.ofEntries(
            Map.entry("authors", "text/plain"),
            Map.entry("changelog", "text/plain"),
            Map.entry("codeowners", "text/plain"),
            Map.entry("containerfile", "text/plain"),
            Map.entry("contributing", "text/plain"),
            Map.entry("copying", "text/plain"),
            Map.entry("dockerfile", "text/plain"),
            Map.entry("gemfile", "text/plain"),
            Map.entry("gnumakefile", "text/plain"),
            Map.entry("jenkinsfile", "text/plain"),
            Map.entry("justfile", "text/plain"),
            Map.entry("licence", "text/plain"),
            Map.entry("license", "text/plain"),
            Map.entry("makefile", "text/plain"),
            Map.entry("notice", "text/plain"),
            Map.entry("procfile", "text/plain"),
            Map.entry("rakefile", "text/plain"),
            Map.entry("readme", "text/plain"),
            Map.entry("vagrantfile", "text/plain"));

    /**
     * MIME types that denote textual content but do not start with {@code text/}.
     */
    private static final Set<String> TEXTUAL = Set.of("application/json", "application/toml", "application/xml",
            "application/yaml", "image/svg+xml");

    private static final String DEFAULT_MIME_TYPE = "application/octet-stream";

    private MimeTypes() {
    }

    /**
     * @param path the path of the file relative to the skill directory
     */
    static String of(String path) {
        String fileName = path.substring(path.lastIndexOf('/') + 1);
        // A leading dot starts a file name, not an extension, i.e. .gitignore has no extension
        int lastDot = fileName.lastIndexOf('.');
        if (lastDot > 0 && lastDot < fileName.length() - 1) {
            String byExtension = BY_EXTENSION.get(fileName.substring(lastDot + 1).toLowerCase(Locale.ROOT));
            if (byExtension != null) {
                return byExtension;
            }
        }
        String lowerCase = fileName.toLowerCase(Locale.ROOT);
        String byName = BY_NAME.get(lowerCase);
        if (byName == null) {
            int firstDot = lowerCase.indexOf('.');
            if (firstDot > 0) {
                byName = BY_NAME.get(lowerCase.substring(0, firstDot));
            }
        }
        if (byName != null) {
            return byName;
        }
        // A dot file without a known extension, such as .gitignore or .editorconfig, is a configuration file
        return lowerCase.startsWith(".") ? "text/plain" : DEFAULT_MIME_TYPE;
    }

    static boolean isTextual(String mimeType) {
        return mimeType != null && (mimeType.startsWith("text/") || TEXTUAL.contains(mimeType));
    }

}

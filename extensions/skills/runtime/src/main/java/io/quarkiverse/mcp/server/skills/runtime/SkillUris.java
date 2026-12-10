package io.quarkiverse.mcp.server.skills.runtime;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import io.quarkiverse.mcp.server.skills.SkillManager;

/**
 * Builds and parses the {@code skill://} URIs of skills, skill files and skill directories.
 * <p>
 * The path segments of a file are percent-encoded (UTF-8) in the URI, so a file name may contain any character but
 * control characters; the names are used exactly as the filesystem provides them, i.e. they are not Unicode-normalized.
 */
public final class SkillUris {

    static final String SCHEME_PREFIX = "skill://";

    /**
     * The URI suffix of the {@code SKILL.md} file of a skill.
     */
    private static final String SKILL_MD_SUFFIX = "/" + SkillManager.SKILL_MD;

    private SkillUris() {
    }

    /**
     * A parsed {@code skill://} URI that identifies a directory of a skill (including the skill root directory).
     *
     * @param skillName the skill name
     * @param directory the directory path relative to the skill root; empty for the skill root directory
     */
    record ParsedDirectoryUri(String skillName, String directory) {
    }

    /**
     * @param skillName (must be valid)
     * @param path the path relative to the skill root directory, e.g. {@code references/checklist.md}
     * @return the URI of the file, e.g. {@code skill://code-review/references/checklist.md}
     */
    static String fileUri(String skillName, String path) {
        return SCHEME_PREFIX + skillName + "/" + encodePath(path);
    }

    /**
     * @param skillName (must be valid)
     * @param directory the directory path relative to the skill root directory; empty for the skill root directory
     * @return the URI of the directory, e.g. {@code skill://code-review/references}; directory URIs have no trailing
     *         slash
     */
    static String directoryUri(String skillName, String directory) {
        return directory.isEmpty()
                ? SCHEME_PREFIX + skillName
                : SCHEME_PREFIX + skillName + "/" + encodePath(directory);
    }

    /**
     * @param uri
     * @return the name of the skill identified by the given skill URI, i.e. the URI of its {@code SKILL.md}, or
     *         {@code null} if the URI does not identify a skill
     */
    static String skillNameOf(String uri) {
        if (uri == null || !uri.startsWith(SCHEME_PREFIX) || !uri.endsWith(SKILL_MD_SUFFIX)) {
            return null;
        }
        String name = uri.substring(SCHEME_PREFIX.length(), uri.length() - SKILL_MD_SUFFIX.length());
        return name.contains("/") ? null : name;
    }

    /**
     * @param uri
     * @return the parsed directory URI, or {@code null} if the URI does not identify a directory of a skill
     */
    static ParsedDirectoryUri parseDirectoryUri(String uri) {
        if (uri == null || !uri.startsWith(SCHEME_PREFIX)) {
            return null;
        }
        String rest = uri.substring(SCHEME_PREFIX.length());
        if (rest.isEmpty() || rest.startsWith("/") || rest.endsWith("/")) {
            return null;
        }
        int firstSlash = rest.indexOf('/');
        if (firstSlash < 0) {
            return new ParsedDirectoryUri(rest, "");
        }
        String directory = decode(rest.substring(firstSlash + 1));
        return directory != null ? new ParsedDirectoryUri(rest.substring(0, firstSlash), directory) : null;
    }

    /**
     * Percent-encodes every segment of a path; the characters that are not reserved by RFC 3986 are kept.
     */
    static String encodePath(String path) {
        StringBuilder result = new StringBuilder(path.length());
        for (byte b : path.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xFF);
            if (c == '/' || (c < 0x80 && (Character.isLetterOrDigit(c) || c == '.' || c == '_' || c == '-' || c == '~'))) {
                result.append(c);
            } else {
                result.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
                        .append(Character.toUpperCase(Character.forDigit(c & 0xF, 16)));
            }
        }
        return result.toString();
    }

    /**
     * @return the decoded path, or {@code null} if it is not a valid percent-encoded UTF-8 string
     */
    static String decode(String encoded) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(encoded.length());
        for (int i = 0; i < encoded.length(); i++) {
            char c = encoded.charAt(i);
            if (c == '%') {
                if (i + 2 >= encoded.length()) {
                    return null;
                }
                int hi = Character.digit(encoded.charAt(i + 1), 16);
                int lo = Character.digit(encoded.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) {
                    return null;
                }
                out.write(hi << 4 | lo);
                i += 2;
            } else if (c < 0x80) {
                out.write(c);
            } else {
                return null;
            }
        }
        return SkillMdParser.tryDecodeUtf8(out.toByteArray());
    }

    /**
     * Validates a path relative to the skill root directory.
     *
     * @param path e.g. {@code references/checklist.md}
     * @throws IllegalArgumentException if the path is not relative, contains unsafe characters or refers to a parent
     */
    public static void validatePath(String path) {
        if (path == null || path.isEmpty() || path.startsWith("/") || path.endsWith("/") || path.contains("\\")
                || path.contains("//")) {
            throw new IllegalArgumentException(
                    "Invalid skill file path [%s]: must be a relative path, e.g. references/checklist.md".formatted(path));
        }
        for (String segment : path.split("/")) {
            if (segment.equals(".") || segment.equals("..") || segment.chars()
                    .anyMatch(c -> Character.isISOControl(c) || c == '\uFFFD')) {
                throw new IllegalArgumentException(
                        "Invalid skill file path [%s]: the segment [%s] must not be a dot segment and must not contain"
                                .formatted(path, segment) + " control characters or unmappable characters");
            }
        }
    }

}

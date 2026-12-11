package io.quarkiverse.mcp.server.skills.runtime;

import java.util.regex.Pattern;

import io.quarkiverse.mcp.server.skills.SkillManager;

/**
 * Builds and parses the {@code skill://} URIs of skills, skill files and skill directories.
 * <p>
 * File names are restricted to a safe character set, so that URIs never need percent-encoding: a path segment must only
 * use ASCII letters, digits, dots, underscores and hyphens.
 */
public final class SkillUris {

    static final String SCHEME_PREFIX = "skill://";

    /**
     * The URI suffix of the {@code SKILL.md} file of a skill.
     */
    private static final String SKILL_MD_SUFFIX = "/" + SkillManager.SKILL_MD;

    private static final Pattern SEGMENT_PATTERN = Pattern.compile("[A-Za-z0-9._-]+");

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
        return SCHEME_PREFIX + skillName + "/" + path;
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
                : SCHEME_PREFIX + skillName + "/" + directory;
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
        return new ParsedDirectoryUri(rest.substring(0, firstSlash), rest.substring(firstSlash + 1));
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
            if (!SEGMENT_PATTERN.matcher(segment).matches() || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException(
                        "Invalid skill file path [%s]: the segment [%s] must only use ASCII letters, digits, dots,"
                                .formatted(path, segment) + " underscores and hyphens");
            }
        }
    }

}

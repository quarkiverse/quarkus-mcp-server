package io.quarkiverse.mcp.server.skills.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Checks the per-skill limits recommended by the
 * <a href="https://modelcontextprotocol.io/extensions/skills/overview">Skills extension</a>.
 * <p>
 * The specification states that a server <em>should not</em> exceed 512 files or 16 MiB per skill, but also that a
 * client <em>must</em> support skills up to these limits and <em>may</em> support larger ones. A skill that exceeds a
 * limit is therefore still served; exceeding a limit is only reported, so that an operator notices a misconfigured
 * root directory before the first {@code skills/list} computes a digest for every file.
 */
public final class SkillLimits {

    /**
     * The total size is not known and is not checked.
     */
    public static final long UNKNOWN_SIZE = -1;

    private SkillLimits() {
    }

    /**
     * @param name the skill name
     * @param fileCount the number of files of the skill, including the {@code SKILL.md}
     * @param totalBytes the total size of the files in bytes, or {@link #UNKNOWN_SIZE} if it is not known
     * @param maxFiles the maximum number of files; {@code 0} or less disables the check
     * @param maxBytes the maximum total size in bytes; {@code 0} or less disables the check
     * @return a message describing the limits that are exceeded, or {@code null} if none is
     */
    public static String exceeded(String name, int fileCount, long totalBytes, int maxFiles, long maxBytes) {
        List<String> exceeded = new ArrayList<>(2);
        if (maxFiles > 0 && fileCount > maxFiles) {
            exceeded.add("%s files (max %s)".formatted(fileCount, maxFiles));
        }
        if (maxBytes > 0 && totalBytes != UNKNOWN_SIZE && totalBytes > maxBytes) {
            exceeded.add("%s (max %s)".formatted(formatSize(totalBytes), formatSize(maxBytes)));
        }
        if (exceeded.isEmpty()) {
            return null;
        }
        return "The skill [%s] exceeds the limits recommended by the Skills extension: %s. The skill is still served; a client is not required to support it."
                .formatted(name, String.join(", ", exceeded));
    }

    static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024.0));
    }

}

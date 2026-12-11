package io.quarkiverse.mcp.server.skills.runtime;

import java.util.Map;
import java.util.regex.Pattern;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Parses and validates the {@code SKILL.md} file of a skill.
 * <p>
 * A {@code SKILL.md} file must begin with YAML frontmatter that contains the mandatory {@code name} and
 * {@code description} fields, as defined by the <a href="https://agentskills.io/specification">Agent Skills
 * specification</a>. All frontmatter fields are preserved unchanged.
 */
public final class SkillMdParser {

    private static final String DELIMITER = "---";

    /**
     * The name of a skill must only use lowercase letters, numbers and hyphens, must start and end with an alphanumeric
     * character and must be at most 64 characters long.
     */
    private static final Pattern NAME_PATTERN = Pattern.compile("^[a-z0-9]+(-[a-z0-9]+)*$");

    private static final int MAX_NAME_LENGTH = 64;
    private static final int MAX_DESCRIPTION_LENGTH = 1024;

    private SkillMdParser() {
    }

    /**
     * Validates a skill name.
     *
     * @throws IllegalArgumentException if the name is not valid
     */
    public static void validateName(String name) {
        if (name == null || name.length() > MAX_NAME_LENGTH || !NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException(
                    "Invalid skill name [%s]: it must only use lowercase letters, numbers and hyphens, start and end"
                            .formatted(name) + " with an alphanumeric character and be at most " + MAX_NAME_LENGTH
                            + " characters long");
        }
    }

    /**
     * A parsed {@code SKILL.md}: the frontmatter fields and the markdown body.
     *
     * @param frontmatter all YAML frontmatter fields, unchanged
     * @param body the markdown content following the frontmatter
     */
    public record ParsedSkillMd(Map<String, Object> frontmatter, String body) {
    }

    /**
     * @param expectedName the expected skill name; the {@code name} field of the frontmatter must match it
     * @param content the content of the {@code SKILL.md} file
     * @return the parsed {@code SKILL.md}
     * @throws IllegalArgumentException if the content is not a valid {@code SKILL.md}
     */
    public static ParsedSkillMd parse(String expectedName, String content) {
        Map<String, Object> frontmatter = frontmatter(expectedName, content);
        int end = endOfFrontmatter(content);
        String body = content.substring(Math.min(end + DELIMITER.length(), content.length()));
        // Skip the newline that terminates the closing delimiter
        if (body.startsWith("\r\n")) {
            body = body.substring(2);
        } else if (body.startsWith("\n")) {
            body = body.substring(1);
        }
        return new ParsedSkillMd(frontmatter, body);
    }

    private static Map<String, Object> frontmatter(String expectedName, String content) {
        if (content == null || content.isBlank()) {
            throw invalid("must not be empty");
        }
        // The file must begin with the opening delimiter
        if (!content.startsWith(DELIMITER)) {
            throw invalid("must begin with the YAML frontmatter delimiter '%s'".formatted(DELIMITER));
        }
        int end = endOfFrontmatter(content);
        if (end < 0) {
            throw invalid("does not contain the closing YAML frontmatter delimiter '%s'".formatted(DELIMITER));
        }
        String block = content.substring(DELIMITER.length(), end);
        Object parsed;
        try {
            parsed = new Yaml(new SafeConstructor(new LoaderOptions())).load(block);
        } catch (RuntimeException e) {
            throw invalid("contains invalid YAML frontmatter: " + e.getMessage());
        }
        if (parsed == null) {
            throw invalid("must contain the YAML frontmatter fields 'name' and 'description'");
        }
        if (!(parsed instanceof Map)) {
            throw invalid("the YAML frontmatter must be a mapping");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> frontmatter = (Map<String, Object>) parsed;

        Object name = frontmatter.get("name");
        if (!(name instanceof String nameStr) || nameStr.isBlank()) {
            throw invalid("the frontmatter must contain a non-blank 'name' field");
        }
        if (nameStr.length() > MAX_NAME_LENGTH || !NAME_PATTERN.matcher(nameStr).matches()) {
            throw invalid("the frontmatter 'name' field [%s] is not valid - it must only use lowercase letters, numbers"
                    .formatted(nameStr) + " and hyphens, start and end with an alphanumeric character and be at most "
                    + MAX_NAME_LENGTH + " characters long");
        }
        if (expectedName != null && !nameStr.equals(expectedName)) {
            throw invalid("the frontmatter 'name' field [%s] does not match the expected skill name [%s] - the name must"
                    .formatted(nameStr, expectedName) + " match the final segment of the skill directory path");
        }
        Object description = frontmatter.get("description");
        if (!(description instanceof String descriptionStr) || descriptionStr.isBlank()) {
            throw invalid("the frontmatter must contain a non-blank 'description' field");
        }
        if (descriptionStr.length() > MAX_DESCRIPTION_LENGTH) {
            throw invalid("the frontmatter 'description' field must be at most " + MAX_DESCRIPTION_LENGTH
                    + " characters long");
        }
        return frontmatter;
    }

    /**
     * @return the index of the start of the closing delimiter, or {@code -1} if there is none
     */
    private static int endOfFrontmatter(String content) {
        int offset = content.startsWith(DELIMITER + "\n")
                ? DELIMITER.length() + 1
                : content.startsWith(DELIMITER + "\r\n")
                        ? DELIMITER.length() + 2
                        : -1;
        if (offset < 0) {
            // The opening delimiter must be followed by a newline
            return -1;
        }
        while (offset < content.length()) {
            int eol = indexOfEol(content, offset);
            String line = content.substring(offset, eol).trim();
            if (DELIMITER.equals(line)) {
                return offset;
            }
            offset = nextLineOffset(content, eol);
        }
        return -1;
    }

    private static int indexOfEol(String content, int offset) {
        int end = content.indexOf('\n', offset);
        return end < 0 ? content.length() : end;
    }

    private static int nextLineOffset(String content, int eol) {
        return eol >= content.length() ? content.length() : eol + 1;
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException("Invalid SKILL.md: " + message);
    }

}

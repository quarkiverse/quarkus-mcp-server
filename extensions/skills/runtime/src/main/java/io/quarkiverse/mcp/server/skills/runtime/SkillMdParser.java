package io.quarkiverse.mcp.server.skills.runtime;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * Parses and validates the {@code SKILL.md} file of a skill.
 * <p>
 * A {@code SKILL.md} file must begin with YAML frontmatter that contains the mandatory {@code name} and
 * {@code description} fields, as defined by the <a href="https://agentskills.io/specification">Agent Skills
 * specification</a>. All frontmatter fields are preserved unchanged, with these exceptions: a field without a value
 * ({@code license:}) is dropped, as it is equivalent to an absent field, and a timestamp ({@code 2024-01-01}) is kept as
 * the string written in the file. The frontmatter is a deeply unmodifiable, JSON-compatible tree: only strings,
 * booleans, numbers, lists and mappings with string keys are supported.
 */
public final class SkillMdParser {

    private static final String DELIMITER = "---";
    private static final String BOM = "\uFEFF";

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
     * @return {@code true} if the name is a valid skill name
     */
    public static boolean isValidName(String name) {
        return name != null && name.length() <= MAX_NAME_LENGTH && NAME_PATTERN.matcher(name).matches();
    }

    /**
     * Validates a skill name.
     *
     * @throws IllegalArgumentException if the name is not valid
     */
    public static void validateName(String name) {
        if (!isValidName(name)) {
            throw new IllegalArgumentException(
                    "Invalid skill name [%s]: it must only use lowercase letters, numbers and hyphens, start and end"
                            .formatted(name) + " with an alphanumeric character and be at most " + MAX_NAME_LENGTH
                            + " characters long");
        }
    }

    /**
     * Decodes the bytes of a {@code SKILL.md} file. Unlike {@code new String(bytes, UTF_8)} the bytes that are not
     * valid UTF-8 are not silently replaced.
     *
     * @throws IllegalArgumentException if the bytes are not valid UTF-8
     */
    public static String decodeUtf8(byte[] bytes) {
        String decoded = tryDecodeUtf8(bytes);
        if (decoded == null) {
            throw invalid("must be encoded in UTF-8");
        }
        return decoded;
    }

    /**
     * @return the decoded text, or {@code null} if the bytes are not valid UTF-8
     */
    static String tryDecodeUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    /**
     * @param expectedName the expected skill name; the {@code name} field of the frontmatter must match it
     * @param content the content of the {@code SKILL.md} file
     * @return the YAML frontmatter fields of the {@code SKILL.md}, unchanged
     * @throws IllegalArgumentException if the content is not a valid {@code SKILL.md}
     */
    public static Map<String, Object> parse(String expectedName, String content) {
        // A UTF-8 byte order mark is not part of the content
        if (content != null && content.startsWith(BOM)) {
            content = content.substring(1);
        }
        return frontmatter(expectedName, content);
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
            parsed = new Yaml(new FrontmatterConstructor()).load(block);
        } catch (RuntimeException e) {
            throw invalid("contains invalid YAML frontmatter: " + e.getMessage());
        }
        if (parsed == null) {
            throw invalid("must contain the YAML frontmatter fields 'name' and 'description'");
        }
        if (!(parsed instanceof Map)) {
            throw invalid("the YAML frontmatter must be a mapping");
        }
        Map<String, Object> frontmatter;
        try {
            frontmatter = normalizeMap(parsed, "");
        } catch (IllegalArgumentException e) {
            throw invalid(e.getMessage());
        }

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
     * Keeps a timestamp as the string written in the file; a {@link java.util.Date} is not what the author wrote.
     */
    private static final class FrontmatterConstructor extends SafeConstructor {

        FrontmatterConstructor() {
            super(new LoaderOptions());
            this.yamlConstructors.put(Tag.TIMESTAMP, new ConstructYamlStr());
        }

    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> normalizeMap(Object value, String path) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<Object, Object> entry : ((Map<Object, Object>) value).entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new IllegalArgumentException("the frontmatter key [%s]%s must be a string"
                        .formatted(entry.getKey(), path.isEmpty() ? "" : " of the field [" + path + "]"));
            }
            String fieldPath = path.isEmpty() ? key : path + "." + key;
            // A field without a value is the same as an absent field
            if (entry.getValue() != null) {
                result.put(key, normalize(entry.getValue(), fieldPath));
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private static Object normalize(Object value, String path) {
        if (value instanceof String || value instanceof Boolean || value instanceof Integer || value instanceof Long
                || value instanceof BigInteger || value instanceof Double) {
            return value;
        }
        if (value instanceof Map) {
            return normalizeMap(value, path);
        }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>(list.size());
            for (Object item : list) {
                if (item == null) {
                    throw new IllegalArgumentException(
                            "the frontmatter field [%s] must not contain an empty list item".formatted(path));
                }
                result.add(normalize(item, path));
            }
            return Collections.unmodifiableList(result);
        }
        throw new IllegalArgumentException("the value of the frontmatter field [%s] has an unsupported type [%s]"
                .formatted(path, value.getClass().getSimpleName()));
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
            // The closing delimiter starts at the beginning of the line: an indented one is part of the YAML content,
            // e.g. a block scalar
            String line = content.substring(offset, eol).stripTrailing();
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

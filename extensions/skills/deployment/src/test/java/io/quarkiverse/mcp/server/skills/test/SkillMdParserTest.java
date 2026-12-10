package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.quarkiverse.mcp.server.skills.runtime.SkillMdParser;

public class SkillMdParserTest {

    private static Map<String, Object> parse(String frontmatterFields) {
        return SkillMdParser.parse("demo", "---\nname: demo\ndescription: A demo.\n" + frontmatterFields + "---\n\nBody\n");
    }

    @Test
    public void testByteOrderMarkIsIgnored() {
        var parsed = SkillMdParser.parse("demo", "\uFEFF---\nname: demo\ndescription: A demo.\n---\n\nBody\n");
        assertEquals("demo", parsed.get("name"));
    }

    @Test
    public void testIndentedDelimiterInBlockScalarDoesNotEndFrontmatter() {
        var parsed = SkillMdParser.parse("demo",
                "---\nname: demo\ndescription: |\n  Before\n  ---\n  After\n---\n\nBody\n");
        assertEquals("Before\n---\nAfter\n", parsed.get("description"));
    }

    @Test
    public void testNullValuesAreDropped() {
        Map<String, Object> frontmatter = parse("license:\nmetadata:\n  author:\n  team: core\n");
        assertFalse(frontmatter.containsKey("license"));
        assertEquals(Map.of("team", "core"), frontmatter.get("metadata"));
    }

    @Test
    public void testTimestampIsKeptAsString() {
        Map<String, Object> frontmatter = parse("released: 2024-01-31\nupdated: 2024-01-31T10:15:30Z\n");
        assertEquals("2024-01-31", frontmatter.get("released"));
        assertEquals("2024-01-31T10:15:30Z", frontmatter.get("updated"));
    }

    @Test
    public void testOrderIsPreservedAndTreeIsUnmodifiable() {
        Map<String, Object> frontmatter = parse("zeta: 1\nalpha: [a, b]\nmeta:\n  k: v\n");
        assertEquals(List.of("name", "description", "zeta", "alpha", "meta"), List.copyOf(frontmatter.keySet()));
        assertThrows(UnsupportedOperationException.class, () -> frontmatter.put("x", "y"));
        assertThrows(UnsupportedOperationException.class, () -> ((List<Object>) frontmatter.get("alpha")).add("c"));
        assertThrows(UnsupportedOperationException.class, () -> ((Map<String, Object>) frontmatter.get("meta")).clear());
    }

    @Test
    public void testUnsupportedValuesAreRejected() {
        // A non-string key
        assertInvalid("1: one\n", "must be a string");
        assertInvalid("meta:\n  true: x\n", "of the field [meta]");
        // An empty list item
        assertInvalid("tags:\n  - a\n  -\n", "empty list item");
        // Types that are not JSON-compatible
        assertInvalid("data: !!binary aGVsbG8=\n", "unsupported type");
        assertInvalid("data: !!set {a, b}\n", "unsupported type");
    }

    private static void assertInvalid(String fields, String expectedMessagePart) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> parse(fields));
        assertTrue(e.getMessage().startsWith("Invalid SKILL.md:"), e.getMessage());
        assertTrue(e.getMessage().contains(expectedMessagePart), e.getMessage());
    }

}

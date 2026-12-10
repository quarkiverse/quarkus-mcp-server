package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import io.quarkiverse.mcp.server.skills.runtime.SkillLimits;

/**
 * Tests the per-skill limits recommended by the Skills extension. The specification says a server <em>should not</em>
 * exceed them and that a client <em>may</em> support larger skills, so exceeding a limit is only reported.
 */
public class SkillLimitsTest {

    static final int MAX_FILES = 512;
    static final long MAX_BYTES = 16 * 1024 * 1024;

    @Test
    public void testWithinLimits() {
        assertNull(SkillLimits.exceeded("ok", 512, MAX_BYTES, MAX_FILES, MAX_BYTES));
        assertNull(SkillLimits.exceeded("ok", 1, 0, MAX_FILES, MAX_BYTES));
    }

    @Test
    public void testTooManyFiles() {
        String message = SkillLimits.exceeded("docs", 513, 1024, MAX_FILES, MAX_BYTES);
        assertNotNull(message);
        assertTrue(message.contains("[docs]"), message);
        assertTrue(message.contains("513 files (max 512)"), message);
        // The size is within the limit, so it is not reported
        assertTrue(message.contains("still served"), message);
    }

    @Test
    public void testTooLarge() {
        String message = SkillLimits.exceeded("docs", 3, MAX_BYTES + 1, MAX_FILES, MAX_BYTES);
        assertNotNull(message);
        assertTrue(message.contains("16.0 MiB (max 16.0 MiB)"), message);
    }

    @Test
    public void testBothExceeded() {
        String message = SkillLimits.exceeded("docs", 1844, 95_000_000L, MAX_FILES, MAX_BYTES);
        assertNotNull(message);
        assertTrue(message.contains("1844 files (max 512)"), message);
        assertTrue(message.contains("90.6 MiB"), message);
    }

    @Test
    public void testUnknownSizeIsNotChecked() {
        // A programmatically registered skill does not know its size - only the file count is checked
        assertNull(SkillLimits.exceeded("generated", 3, SkillLimits.UNKNOWN_SIZE, MAX_FILES, MAX_BYTES));
        assertNotNull(SkillLimits.exceeded("generated", 999, SkillLimits.UNKNOWN_SIZE, MAX_FILES, MAX_BYTES));
    }

    @Test
    public void testChecksCanBeDisabled() {
        assertNull(SkillLimits.exceeded("huge", 100_000, 1L << 40, 0, 0));
        // Only the file count check is disabled, and the size is within the limit
        assertNull(SkillLimits.exceeded("huge", 100_000, 1024, 0, MAX_BYTES));
        assertNotNull(SkillLimits.exceeded("huge", 100_000, 1L << 40, 0, MAX_BYTES));
    }

}

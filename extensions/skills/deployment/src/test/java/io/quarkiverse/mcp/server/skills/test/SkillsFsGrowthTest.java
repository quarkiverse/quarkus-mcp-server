package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.logging.Level;

import jakarta.inject.Inject;

import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.runtime.SkillManagerImpl;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A skill that grows without changing its set of files is checked again; a rescan that finds nothing new is quiet.
 */
public class SkillsFsGrowthTest extends McpServerTest {

    static final Path FS_ROOT = Path.of("target", "skills-fs-growth-test");
    static final String INITIALIZED = "skills.fs.growth.test.initialized";

    static {
        if (System.getProperty(INITIALIZED) == null) {
            System.setProperty(INITIALIZED, "true");
            SkillsTestSupport.deleteRecursively(FS_ROOT);
            SkillsTestSupport.write(FS_ROOT.resolve("grow/SKILL.md"),
                    "---\nname: grow\ndescription: Grows.\n---\n\n# Grow\n");
            SkillsTestSupport.write(FS_ROOT.resolve("grow/data.txt"), "x".repeat(1500));
        }
    }

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .overrideConfigKey("quarkus.mcp.server.skills.fs.roots", SkillsTestSupport.configPath(FS_ROOT))
            .overrideConfigKey("quarkus.mcp.server.skills.max-size", "1K")
            .withApplicationRoot(root -> root.addClasses(SkillsTestSupport.class))
            .setLogRecordPredicate(r -> r.getLevel().equals(Level.WARNING)
                    && SkillManagerImpl.class.getName().equals(r.getLoggerName()))
            // The startup scan and the rescan after the growth; the unchanged rescan logs nothing
            .assertLogRecords(records -> {
                assertEquals(2, records.size(), () -> SkillsFsInvalidTest.formatAll(records));
                for (var record : records) {
                    assertTrue(((ExtLogRecord) record).getFormattedMessage().contains("[grow]"));
                }
            });

    @AfterAll
    static void cleanup() {
        System.clearProperty(INITIALIZED);
        SkillsTestSupport.deleteRecursively(FS_ROOT);
    }

    @Inject
    SkillManager skillManager;

    @Test
    public void testGrowthIsChecked() {
        assertFalse(skillManager.reloadFsSkills().isChanged());
        SkillsTestSupport.write(FS_ROOT.resolve("grow/data.txt"), "x".repeat(3000));
        assertEquals(java.util.List.of("grow"), skillManager.reloadFsSkills().updated());
    }

}

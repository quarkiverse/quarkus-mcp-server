package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Level;

import jakarta.inject.Inject;

import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.McpServer;
import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.runtime.SkillManagerImpl;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A skill that stays invalid is not reported again by every periodic rescan, but it is reported again if it was
 * fixed in the meantime.
 */
public class SkillsFsRepeatedFailureTest extends McpServerTest {

    static final Path FS_ROOT = Path.of("target", "skills-fs-repeated-failure-test");
    static final String INITIALIZED = "skills.fs.repeated.failure.test.initialized";
    static final String VALID = "---\nname: flaky\ndescription: Flaky.\n---\n\n# Flaky\n";

    static {
        if (System.getProperty(INITIALIZED) == null) {
            System.setProperty(INITIALIZED, "true");
            SkillsTestSupport.deleteRecursively(FS_ROOT);
            SkillsTestSupport.write(FS_ROOT.resolve("flaky/notes.md"), "No SKILL.md here.\n");
        }
    }

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .overrideConfigKey("quarkus.mcp.server.skills.fs.roots", SkillsTestSupport.configPath(FS_ROOT))
            .overrideConfigKey("quarkus.mcp.server.skills.fs.scan-interval", "100ms")
            .withApplicationRoot(root -> root.addClasses(SkillsTestSupport.class))
            .setLogRecordPredicate(r -> r.getLevel().equals(Level.WARNING)
                    && SkillManagerImpl.class.getName().equals(r.getLoggerName()))
            // The startup scan and the first scan after the skill was fixed and broken again
            .assertLogRecords(records -> {
                assertEquals(2, records.size(), () -> SkillsFsInvalidTest.formatAll(records));
                for (var record : records) {
                    assertTrue(((ExtLogRecord) record).getFormattedMessage().contains("[flaky]"));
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
    public void testFailureIsReportedOnce() throws Exception {
        // Several periodic rescans see the very same failure
        Thread.sleep(1000);
        // Fix the skill: it is registered by a rescan
        SkillsTestSupport.write(FS_ROOT.resolve("flaky/SKILL.md"), VALID);
        awaitSkill();
        // Break it again, and let several rescans run
        Files.delete(FS_ROOT.resolve("flaky/SKILL.md"));
        Thread.sleep(1000);
    }

    private void awaitSkill() throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            if (skillManager.getSkill("skill://flaky/SKILL.md", McpServer.DEFAULT) != null) {
                break;
            }
            Thread.sleep(100);
        }
        assertNotNull(skillManager.getSkill("skill://flaky/SKILL.md", McpServer.DEFAULT));
    }

}

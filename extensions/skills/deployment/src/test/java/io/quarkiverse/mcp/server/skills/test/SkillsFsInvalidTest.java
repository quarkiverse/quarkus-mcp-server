package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.stream.Collectors;

import jakarta.inject.Inject;

import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.SkillManager.ReloadResult;
import io.quarkiverse.mcp.server.skills.runtime.SkillManagerImpl;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonArray;

/**
 * An invalid skill directory found under a filesystem root must not prevent the server from starting: it is skipped
 * and reported, exactly as it would be during a rescan. A directory whose name cannot be a skill name is not a skill
 * directory at all and is ignored silently.
 */
public class SkillsFsInvalidTest extends McpServerTest {

    static final String DEPLOY_SKILL_MD = """
            ---
            name: deploy
            description: Deploy the application.
            ---

            # Deploy
            """;

    static final Path FS_ROOT = Path.of("target", "skills-fs-invalid-test");

    static final String INITIALIZED = "skills.fs.invalid.test.initialized";

    static {
        // This initializer is executed by both copies of the class; the files must not be written again after the
        // application started - a rescan would find them changed. A system property is shared by the class loaders.
        if (System.getProperty(INITIALIZED) == null) {
            System.setProperty(INITIALIZED, "true");
            SkillsTestSupport.deleteRecursively(FS_ROOT);
            // A valid skill
            SkillsTestSupport.write(FS_ROOT.resolve("deploy/SKILL.md"), DEPLOY_SKILL_MD);
            // A directory without a SKILL.md
            SkillsTestSupport.write(FS_ROOT.resolve("broken/notes.md"), "No SKILL.md here.\n");
            // A SKILL.md whose frontmatter does not declare the mandatory description
            SkillsTestSupport.write(FS_ROOT.resolve("incomplete/SKILL.md"), """
                    ---
                    name: incomplete
                    ---

                    # Incomplete
                    """);
            // Directories that cannot be a skill because their name is not a valid skill name; a skills root directory
            // under version control or next to a build tool is a perfectly normal setup
            SkillsTestSupport.write(FS_ROOT.resolve(".git/HEAD"), "ref: refs/heads/main\n");
            SkillsTestSupport.write(FS_ROOT.resolve("node_modules/left-pad/index.js"), "module.exports = {};\n");
        }
    }

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .overrideConfigKey("quarkus.mcp.server.skills.fs.roots", SkillsTestSupport.configPath(FS_ROOT))
            .withApplicationRoot(root -> root.addClasses(SkillsTestSupport.class))
            .setLogRecordPredicate(r -> r.getLevel().equals(Level.WARNING)
                    && SkillManagerImpl.class.getName().equals(r.getLoggerName()))
            // The records cover the whole lifetime of the test class: the startup scan logs the first warning and the
            // explicit rescan performed by the test method logs the second one
            .assertLogRecords(records -> {
                assertEquals(2, records.size(), () -> "Expected two warnings, got: " + formatAll(records));
                assertSkipped(records.get(0), "found under the skills fs roots");
                assertSkipped(records.get(1), "while rescanning the skills fs roots");
            });

    static void assertSkipped(LogRecord record, String expectedContext) {
        String message = ((ExtLogRecord) record).getFormattedMessage();
        // The two invalid skills are reported together, not one failure at a time
        assertTrue(message.contains("Skipped 2 invalid skill(s) " + expectedContext), message);
        assertTrue(message.contains("[broken]"), message);
        assertTrue(message.contains("[incomplete]"), message);
        // A directory that cannot be a skill is not reported as a broken skill
        assertFalse(message.contains(".git"), message);
        assertFalse(message.contains("node_modules"), message);
    }

    static String formatAll(List<LogRecord> records) {
        return records.stream().map(r -> ((ExtLogRecord) r).getFormattedMessage()).collect(Collectors.joining("\n"));
    }

    @AfterAll
    static void deleteFsRoot() {
        System.clearProperty(INITIALIZED);
        SkillsTestSupport.deleteRecursively(FS_ROOT);
    }

    @Inject
    SkillManager skillManager;

    @Test
    public void testInvalidSkillIsSkipped() {
        try (var client = McpAssured.newStreamableClient()
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect(SkillsTestSupport::assertSkillsAdvertised)) {
            // The server started and serves the valid skill
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/list", null, false))
                    .withAssert(response -> {
                        JsonArray skills = response.getJsonObject("result").getJsonArray("skills");
                        assertEquals(1, skills.size());
                        assertEquals("skill://deploy/SKILL.md", skills.getJsonObject(0).getString("uri"));
                    })
                    .send()
                    .thenAssertResults();
        }

        // A rescan reports the very same failures; an application that requires all skills to be valid can use this
        // to fail at startup
        ReloadResult result = skillManager.reloadFsSkills();
        assertFalse(result.isChanged(), () -> "Unexpected change: " + result);
        assertEquals(Set.of("broken", "incomplete"), result.failed().keySet());
        assertTrue(result.failed().get("broken").contains("SKILL.md"), result.failed().get("broken"));
        assertTrue(result.failed().get("incomplete").contains("description"), result.failed().get("incomplete"));
    }

}

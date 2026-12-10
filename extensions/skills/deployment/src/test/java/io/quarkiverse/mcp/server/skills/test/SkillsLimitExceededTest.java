package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.logging.Level;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.skills.runtime.SkillManagerImpl;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonArray;

/**
 * A skill that exceeds the limits recommended by the Skills extension is still served; only a warning is logged. The
 * specification states that a server should not exceed them, but also that a client may support larger skills.
 */
public class SkillsLimitExceededTest extends McpServerTest {

    static final String BIG_SKILL_MD = """
            ---
            name: big
            description: A skill with more files than recommended.
            ---

            # Big
            """;

    static final Path FS_ROOT = Path.of("target", "skills-limit-test");

    static {
        SkillsTestSupport.deleteRecursively(FS_ROOT);
        SkillsTestSupport.write(FS_ROOT.resolve("big/SKILL.md"), BIG_SKILL_MD);
        // Four files in total, which exceeds the max-files=3 configured below
        SkillsTestSupport.write(FS_ROOT.resolve("big/references/one.md"), "# One\n");
        SkillsTestSupport.write(FS_ROOT.resolve("big/references/two.md"), "# Two\n");
        SkillsTestSupport.write(FS_ROOT.resolve("big/references/three.md"), "# Three\n");
    }

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .overrideConfigKey("quarkus.mcp.server.skills.fs.roots", SkillsTestSupport.configPath(FS_ROOT))
            .overrideConfigKey("quarkus.mcp.server.skills.max-files", "3")
            .withApplicationRoot(root -> root.addClasses(SkillsTestSupport.class))
            .setLogRecordPredicate(r -> r.getLevel().equals(Level.WARNING)
                    && SkillManagerImpl.class.getName().equals(r.getLoggerName()))
            .assertLogRecords(records -> {
                assertEquals(1, records.size(), () -> "Expected exactly one warning, got: " + records);
                String message = records.get(0).getMessage();
                assertTrue(message.contains("[big]"), message);
                assertTrue(message.contains("4 files (max 3)"), message);
            });

    @AfterAll
    static void deleteFsRoot() {
        SkillsTestSupport.deleteRecursively(FS_ROOT);
    }

    @Test
    public void testSkillOverLimitIsStillServed() {
        try (var client = McpAssured.newStreamableClient()
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect()) {
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/list", null, false))
                    .withAssert(response -> {
                        JsonArray skills = response.getJsonObject("result").getJsonArray("skills");
                        assertEquals(1, skills.size());
                        assertEquals("skill://big/SKILL.md", skills.getJsonObject(0).getString("uri"));
                        assertEquals(4, skills.getJsonObject(0).getJsonArray("resources").size());
                    })
                    .send()
                    .thenAssertResults();
        }
    }

}

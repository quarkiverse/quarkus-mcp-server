package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.stream.Collectors;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.McpServer;
import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.SkillManager.ReloadResult;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * File names with spaces and non-ASCII characters are served under percent-encoded URIs.
 */
public class SkillsFsUnicodePathTest extends McpServerTest {

    static final Path FS_ROOT = Path.of("target", "skills-fs-unicode-path-test");
    static final String INITIALIZED = "skills.fs.unicode.path.test.initialized";

    static {
        if (System.getProperty(INITIALIZED) == null) {
            System.setProperty(INITIALIZED, "true");
            SkillsTestSupport.deleteRecursively(FS_ROOT);
            SkillsTestSupport.write(FS_ROOT.resolve("docs/SKILL.md"),
                    "---\nname: docs\ndescription: Docs.\n---\n\n# Docs\n");
            SkillsTestSupport.write(FS_ROOT.resolve("docs/my notes.md"), "notes");
            SkillsTestSupport.write(FS_ROOT.resolve("docs/caf\u00e9/r\u00e9sum\u00e9 100%.md"), "resume");
        }
    }

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .overrideConfigKey("quarkus.mcp.server.skills.fs.roots", SkillsTestSupport.configPath(FS_ROOT))
            .withApplicationRoot(root -> root.addClasses(SkillsTestSupport.class));

    @AfterAll
    static void cleanup() {
        System.clearProperty(INITIALIZED);
        SkillsTestSupport.deleteRecursively(FS_ROOT);
    }

    @Inject
    SkillManager skillManager;

    @Test
    public void testPathsAreEncoded() {
        ReloadResult result = skillManager.reloadFsSkills();
        assertTrue(result.failed().isEmpty(), result::toString);
        var uris = skillManager.getSkill("skill://docs/SKILL.md", McpServer.DEFAULT).resources().stream()
                .map(r -> r.uri()).collect(Collectors.toSet());
        assertTrue(uris.contains("skill://docs/my%20notes.md"), uris::toString);
        assertTrue(uris.contains("skill://docs/caf%C3%A9/r%C3%A9sum%C3%A9%20100%25.md"), uris::toString);

        try (var client = McpAssured.newStreamableClient()
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect(SkillsTestSupport::assertSkillsAdvertised)) {
            client.when()
                    .resourcesRead("skill://docs/caf%C3%A9/r%C3%A9sum%C3%A9%20100%25.md")
                    .withRawAssert(response -> assertEquals("resume", response.getJsonObject("result")
                            .getJsonArray("contents").getJsonObject(0).getString("text")))
                    .send()
                    .thenAssertResults();
            // The directory URI is encoded as well
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "resources/directory/read",
                            new io.vertx.core.json.JsonObject()
                                    .put("uri", "skill://docs/caf%C3%A9"),
                            false))
                    .withAssert(response -> assertEquals("skill://docs/caf%C3%A9/r%C3%A9sum%C3%A9%20100%25.md",
                            response.getJsonObject("result").getJsonArray("resources").getJsonObject(0)
                                    .getString("uri")))
                    .send()
                    .thenAssertResults();
        }
    }

}

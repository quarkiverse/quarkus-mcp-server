package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * Tests {@code quarkus.mcp.server.skills.fs.roots}: a root directory shared by multiple server configurations is
 * registered only once and each of its skills is served by all of them; a server configuration may also list a
 * server-specific root.
 */
public class SkillsFsRootsTest extends McpServerTest {

    static final String DEPLOY_SKILL_MD = """
            ---
            name: deploy
            description: Deploy the application.
            ---

            # Deploy

            Run the deploy script.
            """;

    static final String RELEASE_SKILL_MD = """
            ---
            name: release
            description: Release the application.
            ---

            # Release

            Cut a release.
            """;

    // Fixed paths under the build directory: the test class may be loaded by both the test and the application
    // classloader, and both copies must operate on the same directories
    static final Path SHARED_ROOT = Path.of("target", "skills-fs-roots-test", "shared");
    static final Path BRAVO_ROOT = Path.of("target", "skills-fs-roots-test", "bravo");

    static {
        SkillsTestSupport.deleteRecursively(SHARED_ROOT);
        SkillsTestSupport.deleteRecursively(BRAVO_ROOT);
        SkillsTestSupport.write(SHARED_ROOT.resolve("deploy/SKILL.md"), DEPLOY_SKILL_MD);
        SkillsTestSupport.write(BRAVO_ROOT.resolve("release/SKILL.md"), RELEASE_SKILL_MD);
    }

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> root.addClasses(SkillsTestSupport.class))
            .overrideConfigKey("quarkus.mcp.server.support-multi-server-bindings", "true")
            .overrideConfigKey("quarkus.mcp.server.http.root-path", "/alpha/mcp")
            .overrideConfigKey("quarkus.mcp.server.bravo.http.root-path", "/bravo/mcp")
            // The default server configuration serves only the shared root
            .overrideConfigKey("quarkus.mcp.server.skills.fs.roots", SkillsTestSupport.configPath(SHARED_ROOT))
            // bravo serves the shared root and a server-specific root
            .overrideConfigKey("quarkus.mcp.server.bravo.skills.fs.roots",
                    SkillsTestSupport.configPath(SHARED_ROOT) + "," + SkillsTestSupport.configPath(BRAVO_ROOT));

    @AfterAll
    static void deleteFsRoots() {
        SkillsTestSupport.deleteRecursively(SHARED_ROOT);
        SkillsTestSupport.deleteRecursively(BRAVO_ROOT);
    }

    @Test
    public void testDefaultServer() {
        assertSkills(McpAssured.newStreamableClient()
                .setMcpPath("/alpha/mcp")
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect(SkillsTestSupport::assertSkillsAdvertised), 1, "deploy");
    }

    @Test
    public void testBravoServer() {
        assertSkills(McpAssured.newStreamableClient()
                .setMcpPath("/bravo/mcp")
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect(SkillsTestSupport::assertSkillsAdvertised), 2, "deploy", "release");
    }

    static void assertSkills(McpAssured.McpStreamableTestClient client, int expectedSize, String... expectedSkills) {
        try (client) {
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/list", null, false))
                    .withAssert(response -> {
                        JsonArray skills = response.getJsonObject("result").getJsonArray("skills");
                        assertEquals(expectedSize, skills.size());
                        for (int i = 0; i < expectedSkills.length; i++) {
                            assertEquals("skill://" + expectedSkills[i] + "/SKILL.md",
                                    skills.getJsonObject(i).getString("uri"));
                        }
                    })
                    .send()
                    // The shared skill is readable
                    .resourcesRead("skill://deploy/SKILL.md")
                    .withRawAssert(response -> {
                        JsonObject contents = response.getJsonObject("result").getJsonArray("contents").getJsonObject(0);
                        assertEquals(DEPLOY_SKILL_MD, contents.getString("text"));
                    })
                    .send()
                    .thenAssertResults();
        }
    }

}

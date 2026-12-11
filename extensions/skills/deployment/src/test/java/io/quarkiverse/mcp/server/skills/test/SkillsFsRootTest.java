package io.quarkiverse.mcp.server.skills.test;

import static io.quarkiverse.mcp.server.skills.test.SkillsTestSupport.sha256;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * Tests the skills served from a filesystem directory configured with {@code quarkus.mcp.server.skills.fs-roots}.
 */
public class SkillsFsRootTest extends McpServerTest {

    static final String DEPLOY_SKILL_MD = """
            ---
            name: deploy
            description: Deploy the application.
            ---

            # Deploy

            Run the deploy script.
            """;

    static final String DEPLOY_SCRIPT = "./deploy.sh\n";

    // A fixed path under the build directory: the test class may be loaded by both the test and the application
    // classloader, and both copies must operate on the same directory
    static final Path FS_ROOT = Path.of("target", "skills-fs-root-test");

    static {
        try {
            deleteRecursively(FS_ROOT);
            Path skillDir = FS_ROOT.resolve("deploy");
            Files.createDirectories(skillDir.resolve("scripts"));
            Files.writeString(skillDir.resolve("SKILL.md"), DEPLOY_SKILL_MD, StandardCharsets.UTF_8);
            Files.writeString(skillDir.resolve("scripts/deploy.sh"), DEPLOY_SCRIPT, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .overrideConfigKey("quarkus.mcp.server.skills.fs-roots", SkillsTestSupport.configPath(FS_ROOT))
            .withApplicationRoot(root -> root.addClasses(SkillsTestSupport.class));

    @AfterAll
    static void deleteFsRoot() throws IOException {
        deleteRecursively(FS_ROOT);
    }

    @Test
    public void testStreamable() {
        try (var client = McpAssured.newStreamableClient()
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect(SkillsTestSupport::assertSkillsAdvertised)) {

            // The fs skill is listed with a manifest computed from the bytes served
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/list", null, false))
                    .withAssert(response -> {
                        JsonArray skills = response.getJsonObject("result").getJsonArray("skills");
                        assertEquals(1, skills.size());
                        JsonObject deploy = skills.getJsonObject(0);
                        assertEquals("skill://deploy/SKILL.md", deploy.getString("uri"));
                        assertEquals("deploy", deploy.getJsonObject("frontmatter").getString("name"));
                        assertEquals("Deploy the application.",
                                deploy.getJsonObject("frontmatter").getString("description"));
                        JsonArray resources = deploy.getJsonArray("resources");
                        assertEquals(2, resources.size());
                        assertEquals(sha256(DEPLOY_SKILL_MD), resources.getJsonObject(0).getString("digest"));
                        assertEquals(sha256(DEPLOY_SCRIPT), resources.getJsonObject(1).getString("digest"));
                    })
                    .send()
                    .thenAssertResults();

            // The supporting file is served via resources/read; the MIME type is inferred from the extension and the
            // non-textual content is returned as a base64-encoded blob
            client.when()
                    .resourcesRead("skill://deploy/scripts/deploy.sh")
                    .withRawAssert(response -> {
                        JsonObject contents = response.getJsonObject("result").getJsonArray("contents")
                                .getJsonObject(0);
                        assertEquals("skill://deploy/scripts/deploy.sh", contents.getString("uri"));
                        assertEquals("application/octet-stream", contents.getString("mimeType"));
                        assertEquals(Base64.getEncoder().encodeToString(DEPLOY_SCRIPT.getBytes(StandardCharsets.UTF_8)),
                                contents.getString("blob"));
                    })
                    .send()
                    .thenAssertResults();

            // A modified file is reflected in the manifest - the cached digest is invalidated
            String modifiedScript = "./deploy.sh --dry-run\n";
            writeScript(modifiedScript);
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/get",
                            new JsonObject().put("uri", "skill://deploy/SKILL.md"), false))
                    .withAssert(response -> {
                        JsonObject deploy = response.getJsonObject("result").getJsonObject("skill");
                        assertNotNull(deploy);
                        JsonArray resources = deploy.getJsonArray("resources");
                        assertEquals(2, resources.size());
                        assertEquals(sha256(modifiedScript), resources.getJsonObject(1).getString("digest"));
                        assertNotEquals(sha256(DEPLOY_SCRIPT), resources.getJsonObject(1).getString("digest"));
                    })
                    .send()
                    .thenAssertResults();

            // And served with the new content
            client.when()
                    .resourcesRead("skill://deploy/scripts/deploy.sh")
                    .withRawAssert(response -> {
                        JsonObject contents = response.getJsonObject("result").getJsonArray("contents")
                                .getJsonObject(0);
                        assertEquals(
                                Base64.getEncoder().encodeToString(modifiedScript.getBytes(StandardCharsets.UTF_8)),
                                contents.getString("blob"));
                    })
                    .send()
                    .thenAssertResults();
        }
    }

    private static void writeScript(String content) {
        try {
            Files.writeString(FS_ROOT.resolve("deploy/scripts/deploy.sh"), content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.delete(path);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
    }

}

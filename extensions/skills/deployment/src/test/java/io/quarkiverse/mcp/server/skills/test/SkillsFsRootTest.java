package io.quarkiverse.mcp.server.skills.test;

import static io.quarkiverse.mcp.server.skills.test.SkillsTestSupport.sha256;
import static io.quarkiverse.mcp.server.skills.test.SkillsTestSupport.size;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.logging.Level;

import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.skills.runtime.SkillManagerImpl;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * Tests the skills served from a filesystem directory configured with {@code quarkus.mcp.server.skills.fs.roots}.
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

    // The MIME type is derived from the name only, so the content of this file is irrelevant - .bin is unknown and
    // the file is served as a blob
    static final String PAYLOAD = "pretend this is binary\n";

    // A file that lives outside of the fs root; a symbolic link must never make it readable through a skill
    static final String SECRET = "the secret\n";

    // A fixed path under the build directory: the test class may be loaded by both the test and the application
    // classloader, and both copies must operate on the same directory
    static final Path FS_ROOT = Path.of("target", "skills-fs-root-test");
    static final Path OUTSIDE_DIR = Path.of("target", "skills-fs-root-test-outside");

    // Creating a symbolic link requires an additional privilege on Windows
    static final boolean SYMLINKS_SUPPORTED;

    static {
        SkillsTestSupport.deleteRecursively(FS_ROOT);
        SkillsTestSupport.deleteRecursively(OUTSIDE_DIR);
        SkillsTestSupport.write(FS_ROOT.resolve("deploy/SKILL.md"), DEPLOY_SKILL_MD);
        SkillsTestSupport.write(FS_ROOT.resolve("deploy/scripts/deploy.sh"), DEPLOY_SCRIPT);
        SkillsTestSupport.write(FS_ROOT.resolve("deploy/assets/payload.bin"), PAYLOAD);
        // A hidden file and a hidden directory are not a part of the skill and must not be served
        SkillsTestSupport.write(FS_ROOT.resolve("deploy/.env"), "TOKEN=s3cr3t\n");
        SkillsTestSupport.write(FS_ROOT.resolve("deploy/.git/config"), "[remote \"origin\"]\n");
        SkillsTestSupport.write(OUTSIDE_DIR.resolve("secret.md"), SECRET);
        SYMLINKS_SUPPORTED = SkillsTestSupport.createSymbolicLink(FS_ROOT.resolve("deploy/references/outside.md"),
                OUTSIDE_DIR.resolve("secret.md"));
    }

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .overrideConfigKey("quarkus.mcp.server.skills.fs.roots", SkillsTestSupport.configPath(FS_ROOT))
            .withApplicationRoot(root -> root.addClasses(SkillsTestSupport.class))
            .setLogRecordPredicate(r -> r.getLevel().equals(Level.WARNING)
                    && SkillManagerImpl.class.getName().equals(r.getLoggerName()))
            // The skipped symbolic link is reported once, when the skill is registered during the startup scan
            .assertLogRecords(records -> {
                if (!SYMLINKS_SUPPORTED) {
                    assertTrue(records.isEmpty(), () -> "Unexpected warnings: " + records);
                    return;
                }
                assertEquals(1, records.size(), () -> "Expected a single warning, got: " + records);
                String message = ((ExtLogRecord) records.get(0)).getFormattedMessage();
                assertTrue(message.contains("Ignored 1 symbolic link(s)"), message);
                assertTrue(message.contains("[deploy]"), message);
                assertTrue(message.contains("references/outside.md"), message);
            });

    @AfterAll
    static void deleteFsRoot() {
        SkillsTestSupport.deleteRecursively(FS_ROOT);
        SkillsTestSupport.deleteRecursively(OUTSIDE_DIR);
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
                        // Sorted by path: SKILL.md, assets/payload.bin, scripts/deploy.sh; the hidden files and the
                        // symbolic link found in the skill directory are not served
                        JsonArray resources = deploy.getJsonArray("resources");
                        assertEquals(3, resources.size(), () -> "Unexpected resources: " + resources);
                        assertEquals(sha256(DEPLOY_SKILL_MD), resources.getJsonObject(0).getString("digest"));
                        assertEquals(sha256(PAYLOAD), resources.getJsonObject(1).getString("digest"));
                        assertEquals(sha256(DEPLOY_SCRIPT), resources.getJsonObject(2).getString("digest"));
                    })
                    .send()
                    .thenAssertResults();

            // The size of a filesystem file is read from the file attributes when it is registered
            client.when()
                    .resourcesList(page -> {
                        assertEquals(size(DEPLOY_SCRIPT), page.findByUri("skill://deploy/scripts/deploy.sh").size());
                        assertEquals("A supporting file of the skill [deploy].",
                                page.findByUri("skill://deploy/assets/payload.bin").description());
                    })
                    .thenAssertResults();

            // The supporting file is served via resources/read; the MIME type is inferred from the extension and a
            // shell script is textual, so it is returned as text rather than as a base64-encoded blob
            client.when()
                    .resourcesRead("skill://deploy/scripts/deploy.sh")
                    .withRawAssert(response -> {
                        JsonObject contents = response.getJsonObject("result").getJsonArray("contents")
                                .getJsonObject(0);
                        assertEquals("skill://deploy/scripts/deploy.sh", contents.getString("uri"));
                        assertEquals("text/x-shellscript", contents.getString("mimeType"));
                        assertEquals(DEPLOY_SCRIPT, contents.getString("text"));
                        assertNull(contents.getString("blob"));
                    })
                    .send()
                    .thenAssertResults();

            // A file whose type cannot be derived from its name is still served as a base64-encoded blob
            client.when()
                    .resourcesRead("skill://deploy/assets/payload.bin")
                    .withRawAssert(response -> {
                        JsonObject contents = response.getJsonObject("result").getJsonArray("contents")
                                .getJsonObject(0);
                        assertEquals("application/octet-stream", contents.getString("mimeType"));
                        assertEquals(Base64.getEncoder().encodeToString(PAYLOAD.getBytes(StandardCharsets.UTF_8)),
                                contents.getString("blob"));
                    })
                    .send()
                    .thenAssertResults();

            // A modified file is reflected in the manifest - the cached digest is invalidated
            String modifiedScript = "./deploy.sh --dry-run\n";
            SkillsTestSupport.write(FS_ROOT.resolve("deploy/scripts/deploy.sh"), modifiedScript);
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/get",
                            new JsonObject().put("uri", "skill://deploy/SKILL.md"), false))
                    .withAssert(response -> {
                        JsonObject deploy = response.getJsonObject("result").getJsonObject("skill");
                        assertNotNull(deploy);
                        JsonArray resources = deploy.getJsonArray("resources");
                        assertEquals(3, resources.size());
                        assertEquals(sha256(modifiedScript), resources.getJsonObject(2).getString("digest"));
                        assertNotEquals(sha256(DEPLOY_SCRIPT), resources.getJsonObject(2).getString("digest"));
                    })
                    .send()
                    .thenAssertResults();

            // And served with the new content
            client.when()
                    .resourcesRead("skill://deploy/scripts/deploy.sh")
                    .withRawAssert(response -> {
                        JsonObject contents = response.getJsonObject("result").getJsonArray("contents")
                                .getJsonObject(0);
                        assertEquals(modifiedScript, contents.getString("text"));
                    })
                    .send()
                    .thenAssertResults();

            // A hidden file and a file found in a hidden directory are not a part of the skill: they are not
            // registered as resources and cannot be read
            assertNotFound(client, "skill://deploy/.env");
            assertNotFound(client, "skill://deploy/.git/config");

            if (SYMLINKS_SUPPORTED) {
                // A symbolic link found in the skill directory is not served either - a skill must not serve a file
                // that lives outside of its directory
                assertNotFound(client, "skill://deploy/references/outside.md");

                // A file that is replaced by a symbolic link after the skill directory was scanned is not served
                // either: the resource is registered but the file is read with NOFOLLOW_LINKS
                assertTrue(SkillsTestSupport.createSymbolicLink(FS_ROOT.resolve("deploy/scripts/deploy.sh"),
                        OUTSIDE_DIR.resolve("secret.md")));
                client.when()
                        .resourcesRead("skill://deploy/scripts/deploy.sh")
                        .withErrorAssert(error -> {
                            assertEquals(JsonRpcErrorCodes.INTERNAL_ERROR, error.code());
                            assertFalse(error.message().contains(SECRET.trim()), error.message());
                        })
                        .send()
                        .thenAssertResults();
            }
        }
    }

    static void assertNotFound(McpStreamableTestClient client, String uri) {
        client.when()
                .resourcesRead(uri)
                .withErrorAssert(error -> {
                    assertEquals(JsonRpcErrorCodes.RESOURCE_NOT_FOUND, error.code());
                    assertEquals("Resource not found: " + uri, error.message());
                })
                .send()
                .thenAssertResults();
    }

}

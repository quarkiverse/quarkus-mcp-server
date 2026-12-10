package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.SkillManager.ReloadResult;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * Tests {@link SkillManager#reloadFsSkills()}: a rescan of the {@code quarkus.mcp.server.skills.fs.roots} directories
 * keeps the skills served in sync with the filesystem and leaves classpath skills alone.
 */
public class SkillsFsReloadTest extends McpServerTest {

    static final String DEPLOY_SKILL_MD = """
            ---
            name: deploy
            description: Deploy the application.
            ---

            # Deploy

            Run the deploy script.
            """;

    static final String DEPLOY_SCRIPT = "./deploy.sh\n";

    static final String RELEASE_SKILL_MD = """
            ---
            name: release
            description: Cut a release.
            ---

            # Release

            Tag and publish.
            """;

    // A fixed path under the build directory: the test class may be loaded by both the test and the application
    // classloader, and both copies must operate on the same directory
    static final Path FS_ROOT = Path.of("target", "skills-fs-reload-test");

    static final String INITIALIZED = "skills.fs.reload.test.initialized";

    static {
        // This initializer is executed by both copies of the class; the files must not be written again after the
        // application started - a rescan would find them changed. A system property is shared by the class loaders.
        if (System.getProperty(INITIALIZED) == null) {
            System.setProperty(INITIALIZED, "true");
            SkillsTestSupport.deleteRecursively(FS_ROOT);
            SkillsTestSupport.write(FS_ROOT.resolve("deploy/SKILL.md"), DEPLOY_SKILL_MD);
            SkillsTestSupport.write(FS_ROOT.resolve("deploy/scripts/deploy.sh"), DEPLOY_SCRIPT);
        }
    }

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .overrideConfigKey("quarkus.mcp.server.skills.fs.roots", SkillsTestSupport.configPath(FS_ROOT))
            .withApplicationRoot(root -> {
                SkillsTestSupport.addSkillFixtures(root);
                root.addClasses(SkillsFsReloadTest.class, SkillsTestSupport.class);
            });

    @AfterAll
    static void deleteFsRoot() {
        System.clearProperty(INITIALIZED);
        SkillsTestSupport.deleteRecursively(FS_ROOT);
    }

    @Inject
    SkillManager skillManager;

    @Test
    public void testReload() throws IOException {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .setOpenSubsidiarySse(true)
                .build()
                .connect(SkillsTestSupport::assertSkillsAdvertised);

        // Wait for the subsidiary SSE debug log notification
        client.waitForNotifications(1);
        int notifications = 1;

        // Two classpath skills and one filesystem skill
        assertListedSkills(client, "code-review", "deploy", "summarize");

        // A new skill directory is picked up
        SkillsTestSupport.write(FS_ROOT.resolve("release/SKILL.md"), RELEASE_SKILL_MD);
        ReloadResult result = skillManager.reloadFsSkills();
        assertEquals(List.of("release"), result.added());
        assertEquals(List.of(), result.updated());
        assertEquals(List.of(), result.removed());
        assertTrue(result.failed().isEmpty(), () -> "Unexpected failures: " + result.failed());
        assertListChanged(client, ++notifications);
        assertListedSkills(client, "code-review", "deploy", "release", "summarize");

        // ...and its files are readable right away
        client.when()
                .resourcesRead("skill://release/SKILL.md")
                .withRawAssert(response -> assertEquals(RELEASE_SKILL_MD, response.getJsonObject("result")
                        .getJsonArray("contents").getJsonObject(0).getString("text")))
                .send()
                .thenAssertResults();

        // A changed frontmatter is an update - the description is user-visible
        SkillsTestSupport.write(FS_ROOT.resolve("deploy/SKILL.md"),
                DEPLOY_SKILL_MD.replace("Deploy the application.", "Ship it."));
        ReloadResult frontmatterChange = skillManager.reloadFsSkills();
        assertEquals(List.of("deploy"), frontmatterChange.updated());
        assertListChanged(client, ++notifications);
        client.when()
                .message(SkillsTestSupport.newRequest(client, "skills/get",
                        new JsonObject().put("uri", "skill://deploy/SKILL.md"), false))
                .withAssert(response -> assertEquals("Ship it.", response.getJsonObject("result")
                        .getJsonObject("skill").getJsonObject("frontmatter").getString("description")))
                .send()
                .thenAssertResults();

        // The content of a file is read when the client calls resources/read, i.e. the client reads the new content
        // before any rescan; only a rescan refreshes the size listed by resources/list and notifies the clients
        assertResourceSize(client, "skill://deploy/scripts/deploy.sh", DEPLOY_SCRIPT.length());
        SkillsTestSupport.write(FS_ROOT.resolve("deploy/scripts/deploy.sh"), "./deploy.sh --dry-run\n");
        assertResourceText(client, "skill://deploy/scripts/deploy.sh", "./deploy.sh --dry-run\n");
        assertResourceSize(client, "skill://deploy/scripts/deploy.sh", DEPLOY_SCRIPT.length());
        ReloadResult contentChange = skillManager.reloadFsSkills();
        assertEquals(List.of("deploy"), contentChange.updated());
        assertListChanged(client, ++notifications);
        assertResourceSize(client, "skill://deploy/scripts/deploy.sh", "./deploy.sh --dry-run\n".length());

        // Nothing changed since: a rescan reports nothing and sends no notification
        ReloadResult unchanged = skillManager.reloadFsSkills();
        assertFalse(unchanged.isChanged(), () -> "Unexpected change: " + unchanged);
        assertEquals(notifications, client.snapshot().notifications().size());

        // An edit that keeps the size is detected too
        SkillsTestSupport.write(FS_ROOT.resolve("deploy/scripts/deploy.sh"), "./deploy.sh --dry-RUN\n");
        assertEquals(List.of("deploy"), skillManager.reloadFsSkills().updated());
        assertListChanged(client, ++notifications);

        // ...even if the modification time is restored, as long as the change time is available
        Path script = FS_ROOT.resolve("deploy/scripts/deploy.sh");
        if (hasChangeTime(script)) {
            FileTime lastModified = Files.getLastModifiedTime(script);
            SkillsTestSupport.write(script, "./deploy.sh --dry-run\n");
            Files.setLastModifiedTime(script, lastModified);
            assertEquals(List.of("deploy"), skillManager.reloadFsSkills().updated());
            assertListChanged(client, ++notifications);
        }

        // A new supporting file changes the set of files, so the skill is re-registered
        SkillsTestSupport.write(FS_ROOT.resolve("deploy/references/rollback.md"), "# Rollback\n");
        ReloadResult fileAdded = skillManager.reloadFsSkills();
        assertEquals(List.of("deploy"), fileAdded.updated());
        assertListChanged(client, ++notifications);
        client.when()
                .resourcesRead("skill://deploy/references/rollback.md")
                .withRawAssert(response -> assertEquals("# Rollback\n", response.getJsonObject("result")
                        .getJsonArray("contents").getJsonObject(0).getString("text")))
                .send()
                .thenAssertResults();

        // A removed directory is no longer served
        SkillsTestSupport.deleteRecursively(FS_ROOT.resolve("release"));
        ReloadResult removed = skillManager.reloadFsSkills();
        assertEquals(List.of("release"), removed.removed());
        assertListChanged(client, ++notifications);
        assertListedSkills(client, "code-review", "deploy", "summarize");

        // An invalid skill directory is skipped and reported; the other skills are untouched
        SkillsTestSupport.write(FS_ROOT.resolve("broken/notes.md"), "No SKILL.md here.\n");
        ReloadResult broken = skillManager.reloadFsSkills();
        assertFalse(broken.isChanged(), () -> "Unexpected change: " + broken);
        assertEquals(Set.of("broken"), broken.failed().keySet());
        assertTrue(broken.failed().get("broken").contains("SKILL.md"), broken.failed().get("broken"));
        assertEquals(notifications, client.snapshot().notifications().size());
        assertListedSkills(client, "code-review", "deploy", "summarize");

        // A directory that collides with a classpath skill is skipped; the classpath skill keeps serving
        SkillsTestSupport.write(FS_ROOT.resolve("code-review/SKILL.md"), """
                ---
                name: code-review
                description: From the filesystem.
                ---

                # Code review
                """);
        ReloadResult collision = skillManager.reloadFsSkills();
        assertFalse(collision.isChanged(), () -> "Unexpected change: " + collision);
        assertTrue(collision.failed().containsKey("code-review"), () -> "Expected a failure: " + collision.failed());
        assertEquals(notifications, client.snapshot().notifications().size());
        client.when()
                .message(SkillsTestSupport.newRequest(client, "skills/get",
                        new JsonObject().put("uri", "skill://code-review/SKILL.md"), false))
                .withAssert(response -> assertEquals("Review code using the team's checklist.",
                        response.getJsonObject("result").getJsonObject("skill").getJsonObject("frontmatter")
                                .getString("description")))
                .send()
                .thenAssertResults();

        client.disconnect();
    }

    private static boolean hasChangeTime(Path file) {
        try {
            return Files.getAttribute(file, "unix:ctime") instanceof FileTime;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static void assertResourceSize(McpStreamableTestClient client, String uri, int expected) {
        client.when()
                .resourcesList(page -> assertEquals(expected, page.findByUri(uri).size()))
                .thenAssertResults();
    }

    private static void assertResourceText(McpStreamableTestClient client, String uri, String expected) {
        client.when()
                .resourcesRead(uri)
                .withRawAssert(response -> assertEquals(expected, response.getJsonObject("result")
                        .getJsonArray("contents").getJsonObject(0).getString("text")))
                .send()
                .thenAssertResults();
    }

    private static void assertListChanged(McpStreamableTestClient client, int expectedCount) {
        List<JsonObject> notifications = client.waitForNotifications(expectedCount).notifications();
        assertEquals("notifications/resources/list_changed",
                notifications.get(expectedCount - 1).getString("method"));
    }

    private static void assertListedSkills(McpStreamableTestClient client, String... expectedNames) {
        client.when()
                .message(SkillsTestSupport.newRequest(client, "skills/list", null, false))
                .withAssert(response -> {
                    JsonArray skills = response.getJsonObject("result").getJsonArray("skills");
                    List<String> names = skills.stream()
                            .map(JsonObject.class::cast)
                            .map(skill -> skill.getJsonObject("frontmatter").getString("name"))
                            .collect(Collectors.toList());
                    assertEquals(List.of(expectedNames), names);
                })
                .send()
                .thenAssertResults();
    }

}

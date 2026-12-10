package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.McpServer;
import io.quarkiverse.mcp.server.ResourceManager;
import io.quarkiverse.mcp.server.ResourceResponse;
import io.quarkiverse.mcp.server.TextResourceContents;
import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.SkillManager.ReloadResult;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A skill whose registration fails partway - here because a resource with the same URI as one of its files exists - is
 * rolled back: no resource of the skill stays registered, the resource that caused the failure is not touched, and an
 * fs skill keeps the state it had before.
 */
public class SkillsRegistrationFailureTest extends McpServerTest {

    static final String SKILL_MD = """
            ---
            name: %s
            description: A skill.
            ---

            # Skill
            """;

    static final Path FS_ROOT = Path.of("target", "skills-registration-failure-test");

    static {
        SkillsTestSupport.deleteRecursively(FS_ROOT);
        SkillsTestSupport.write(FS_ROOT.resolve("deploy/SKILL.md"), SKILL_MD.formatted("deploy"));
        SkillsTestSupport.write(FS_ROOT.resolve("deploy/scripts/deploy.sh"), "./deploy.sh\n");
    }

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .overrideConfigKey("quarkus.mcp.server.skills.fs.roots", SkillsTestSupport.configPath(FS_ROOT))
            .withApplicationRoot(root -> root.addClasses(SkillsRegistrationFailureTest.class, SkillsTestSupport.class));

    @AfterAll
    static void deleteFsRoot() {
        SkillsTestSupport.deleteRecursively(FS_ROOT);
    }

    @Inject
    SkillManager skillManager;

    @Inject
    ResourceManager resourceManager;

    @Test
    public void testProgrammaticSkill() {
        // The files are registered in the order of their paths: SKILL.md, a.md, b.md
        registerConflict("skill://foo/b.md");
        assertThrows(IllegalArgumentException.class, () -> skillManager.newSkill("foo")
                .setSkillMd(SKILL_MD.formatted("foo"))
                .addFile("a.md", () -> bytes("a"))
                .addFile("b.md", () -> bytes("b"))
                .register());
        assertNull(skillManager.getSkill("skill://foo/SKILL.md", McpServer.DEFAULT));
        try (var client = connect()) {
            // Only the resource of someone else is left
            assertSkillUris(client, "skill://foo/", "skill://foo/b.md");
        }

        // Once the conflict is gone, the skill can be registered
        resourceManager.removeResource("skill://foo/b.md", McpServer.DEFAULT);
        skillManager.newSkill("foo")
                .setSkillMd(SKILL_MD.formatted("foo"))
                .addFile("a.md", () -> bytes("a"))
                .addFile("b.md", () -> bytes("b"))
                .register();
        try (var client = connect()) {
            assertSkillUris(client, "skill://foo/", "skill://foo/SKILL.md", "skill://foo/a.md", "skill://foo/b.md");
        }
        skillManager.removeSkill("skill://foo/SKILL.md", McpServer.DEFAULT);
    }

    @Test
    public void testFsSkill() {
        try (var client = connect()) {
            assertSkillUris(client, "skill://", "skill://deploy/SKILL.md", "skill://deploy/scripts/deploy.sh");

            // A new skill directory: nothing is left of the failed registration
            SkillsTestSupport.write(FS_ROOT.resolve("release/SKILL.md"), SKILL_MD.formatted("release"));
            SkillsTestSupport.write(FS_ROOT.resolve("release/b.md"), "b\n");
            registerConflict("skill://release/b.md");
            ReloadResult added = skillManager.reloadFsSkills();
            assertEquals(List.of(), added.added());
            assertTrue(added.failed().containsKey("release"), () -> "Expected a failure: " + added.failed());
            assertNull(skillManager.getSkill("skill://release/SKILL.md", McpServer.DEFAULT));
            assertSkillUris(client, "skill://", "skill://deploy/SKILL.md", "skill://deploy/scripts/deploy.sh",
                    "skill://release/b.md");

            // The failure is not permanent
            resourceManager.removeResource("skill://release/b.md", McpServer.DEFAULT);
            ReloadResult retried = skillManager.reloadFsSkills();
            assertEquals(List.of("release"), retried.added());
            assertTrue(retried.failed().isEmpty(), () -> "Unexpected failures: " + retried.failed());

            // An update that fails keeps the previous state of the skill
            SkillsTestSupport.write(FS_ROOT.resolve("deploy/b.md"), "b\n");
            registerConflict("skill://deploy/b.md");
            ReloadResult updated = skillManager.reloadFsSkills();
            assertEquals(List.of(), updated.updated());
            assertTrue(updated.failed().containsKey("deploy"), () -> "Expected a failure: " + updated.failed());
            assertNotNull(skillManager.getSkill("skill://deploy/SKILL.md", McpServer.DEFAULT));
            assertEquals(2, skillManager.getSkill("skill://deploy/SKILL.md", McpServer.DEFAULT).resources().size());
            assertSkillUris(client, "skill://", "skill://deploy/SKILL.md", "skill://deploy/scripts/deploy.sh",
                    "skill://deploy/b.md", "skill://release/SKILL.md", "skill://release/b.md");
            client.when()
                    .resourcesRead("skill://deploy/scripts/deploy.sh")
                    .withRawAssert(response -> assertEquals("./deploy.sh\n", response.getJsonObject("result")
                            .getJsonArray("contents").getJsonObject(0).getString("text")))
                    .send()
                    .thenAssertResults();

            // The failure is not permanent either
            resourceManager.removeResource("skill://deploy/b.md", McpServer.DEFAULT);
            ReloadResult retriedUpdate = skillManager.reloadFsSkills();
            assertEquals(List.of("deploy"), retriedUpdate.updated());
            assertFalse(retriedUpdate.failed().containsKey("deploy"));
            assertSkillUris(client, "skill://", "skill://deploy/SKILL.md", "skill://deploy/b.md",
                    "skill://deploy/scripts/deploy.sh",
                    "skill://release/SKILL.md", "skill://release/b.md");
        }
    }

    private void registerConflict(String uri) {
        resourceManager.newResource("conflict-" + uri.replaceAll("[^a-z]", "-"))
                .setUri(uri)
                .setDescription("A resource that is not a part of a skill.")
                .setHandler(args -> new ResourceResponse(new TextResourceContents(uri, "conflict", "text/plain")))
                .register();
    }

    private static McpStreamableTestClient connect() {
        return McpAssured.newStreamableClient()
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect();
    }

    private static void assertSkillUris(McpStreamableTestClient client, String prefix, String... expected) {
        client.when()
                .resourcesList(page -> {
                    List<String> uris = page.resources().stream().map(r -> r.uri())
                            .filter(uri -> uri.startsWith(prefix)).sorted().toList();
                    assertEquals(List.of(expected).stream().sorted().toList(), uris);
                })
                .thenAssertResults();
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

}

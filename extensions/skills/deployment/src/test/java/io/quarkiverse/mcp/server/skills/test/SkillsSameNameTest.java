package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.McpServer;
import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.SkillManager.ReloadResult;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * The name of a skill must be unique per server, just like the name of a tool: skills with the same name can be served
 * by different servers, whatever their origin is.
 */
public class SkillsSameNameTest extends McpServerTest {

    static final String SKILL_MD = """
            ---
            name: %s
            description: %s
            ---

            # %s
            """;

    static String skillMd(String name, String description) {
        return SKILL_MD.formatted(name, description, description);
    }

    static final Path ALPHA_ROOT = Path.of("target", "skills-same-name-test", "alpha");
    static final Path BRAVO_ROOT = Path.of("target", "skills-same-name-test", "bravo");

    static final String INITIALIZED = "skills.same.name.test.initialized";

    static {
        // This initializer is executed by both copies of the class; the files must not be written again after the
        // application started - a rescan would find them changed. A system property is shared by the class loaders.
        if (System.getProperty(INITIALIZED) == null) {
            System.setProperty(INITIALIZED, "true");
            SkillsTestSupport.deleteRecursively(ALPHA_ROOT);
            SkillsTestSupport.deleteRecursively(BRAVO_ROOT);
            // The same skill name in the root directories of two servers
            SkillsTestSupport.write(ALPHA_ROOT.resolve("deploy/SKILL.md"), skillMd("deploy", "Alpha deploy"));
            SkillsTestSupport.write(BRAVO_ROOT.resolve("deploy/SKILL.md"), skillMd("deploy", "Bravo deploy"));
            // A classpath skill served by bravo has the same name as an fs skill served by alpha
            SkillsTestSupport.write(ALPHA_ROOT.resolve("code-review/SKILL.md"),
                    skillMd("code-review", "Alpha code review"));
        }
    }

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> {
                root.addClasses(SkillsSameNameTest.class, SkillsTestSupport.class);
                SkillsTestSupport.addSkillFixtures(root);
            })
            .overrideConfigKey("quarkus.mcp.server.support-multi-server-bindings", "true")
            .overrideConfigKey("quarkus.mcp.server.http.root-path", "/alpha/mcp")
            .overrideConfigKey("quarkus.mcp.server.bravo.http.root-path", "/bravo/mcp")
            // The debug log notification that is sent when a subsidiary SSE stream opens
            .overrideRuntimeConfigKey("quarkus.mcp.server.bravo.client-logging.default-level", "DEBUG")
            // code-review is served by bravo, summarize by the default server
            .overrideConfigKey("quarkus.mcp.server.bravo.skills.includes", "code-review")
            .overrideConfigKey("quarkus.mcp.server.skills.includes", "summarize")
            .overrideConfigKey("quarkus.mcp.server.skills.fs.roots", SkillsTestSupport.configPath(ALPHA_ROOT))
            .overrideConfigKey("quarkus.mcp.server.bravo.skills.fs.roots", SkillsTestSupport.configPath(BRAVO_ROOT));

    @AfterAll
    static void deleteFsRoots() {
        System.clearProperty(INITIALIZED);
        SkillsTestSupport.deleteRecursively(ALPHA_ROOT);
        SkillsTestSupport.deleteRecursively(BRAVO_ROOT);
    }

    @Inject
    SkillManager skillManager;

    @Test
    public void testFsAndClasspathSkills() {
        // Nothing is reported as a failure during the startup scan or a rescan
        ReloadResult result = skillManager.reloadFsSkills();
        assertTrue(!result.isChanged() && result.failed().isEmpty(), () -> "Unexpected result: " + result);

        try (var alpha = connect("/alpha/mcp"); var bravo = connect("/bravo/mcp")) {
            Map<String, String> alphaSkills = listSkills(alpha);
            assertEquals(List.of("code-review", "deploy", "summarize"), List.copyOf(alphaSkills.keySet()));
            assertEquals("Alpha code review", alphaSkills.get("code-review"));
            assertEquals("Alpha deploy", alphaSkills.get("deploy"));

            Map<String, String> bravoSkills = listSkills(bravo);
            assertEquals(List.of("code-review", "deploy"), List.copyOf(bravoSkills.keySet()));
            assertEquals("Review code using the team's checklist.", bravoSkills.get("code-review"));
            assertEquals("Bravo deploy", bravoSkills.get("deploy"));

            assertEquals(skillMd("deploy", "Alpha deploy"), read(alpha, "skill://deploy/SKILL.md"));
            assertEquals(skillMd("deploy", "Bravo deploy"), read(bravo, "skill://deploy/SKILL.md"));
        }
    }

    @Test
    public void testProgrammaticSkills() {
        // The same name on different servers
        skillManager.newSkill("weather").setSkillMd(skillMd("weather", "Bravo weather"))
                .addFile("table.csv", () -> bytes("bravo"))
                .setServerNames("bravo").register();
        // The name is taken for bravo, nothing is left registered for the default server
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> skillManager.newSkill("weather").setSkillMd(skillMd("weather", "Duplicate"))
                        .addFile("table.csv", () -> bytes("duplicate"))
                        .setServerNames(McpServer.DEFAULT, "bravo").register());
        assertTrue(e.getMessage().contains("[bravo]"), e.getMessage());
        assertNull(skillManager.getSkill("skill://weather/SKILL.md", McpServer.DEFAULT));
        skillManager.newSkill("weather").setSkillMd(skillMd("weather", "Alpha weather"))
                .addFile("table.csv", () -> bytes("alpha"))
                .setServerNames(McpServer.DEFAULT).register();

        try (var alpha = connect("/alpha/mcp"); var bravo = connect("/bravo/mcp")) {
            assertEquals("Alpha weather", listSkills(alpha).get("weather"));
            assertEquals("Bravo weather", listSkills(bravo).get("weather"));
            assertEquals("alpha", read(alpha, "skill://weather/table.csv"));
            assertEquals("bravo", read(bravo, "skill://weather/table.csv"));

            // Removing the skill from one server does not affect the other
            assertNotNull(skillManager.removeSkill("skill://weather/SKILL.md", McpServer.DEFAULT));
            assertNull(skillManager.getSkill("skill://weather/SKILL.md", McpServer.DEFAULT));
            assertNotNull(skillManager.getSkill("skill://weather/SKILL.md", "bravo"));
            assertEquals(null, listSkills(alpha).get("weather"));
            assertEquals("bravo", read(bravo, "skill://weather/table.csv"));
        }
        skillManager.removeSkill("skill://weather/SKILL.md", "bravo");
    }

    @Test
    public void testOnlyProgrammaticSkillsCanBeRemoved() {
        // An fs skill and a classpath skill
        assertNull(skillManager.removeSkill("skill://deploy/SKILL.md", McpServer.DEFAULT));
        assertNull(skillManager.removeSkill("skill://code-review/SKILL.md", McpServer.DEFAULT));
        assertNull(skillManager.removeSkill("skill://code-review/SKILL.md", "bravo"));
        assertNotNull(skillManager.getSkill("skill://deploy/SKILL.md", McpServer.DEFAULT));
        assertNotNull(skillManager.getSkill("skill://code-review/SKILL.md", "bravo"));
        try (var alpha = connect("/alpha/mcp"); var bravo = connect("/bravo/mcp")) {
            assertEquals(skillMd("deploy", "Alpha deploy"), read(alpha, "skill://deploy/SKILL.md"));
            assertEquals(List.of("code-review", "deploy"), List.copyOf(listSkills(bravo).keySet()));
        }
    }

    @Test
    public void testRemovalSendsListChanged() {
        skillManager.newSkill("forecast").setSkillMd(skillMd("forecast", "Forecast"))
                .setServerNames(McpServer.DEFAULT, "bravo").register();
        McpStreamableTestClient alpha = connect("/alpha/mcp", true);
        McpStreamableTestClient bravo = connect("/bravo/mcp", true);
        try (alpha; bravo) {
            // The subsidiary SSE debug log notification
            alpha.waitForNotifications(1);
            bravo.waitForNotifications(1);

            assertNotNull(skillManager.removeSkill("skill://forecast/SKILL.md", McpServer.DEFAULT));
            // Only the clients of the server the skill was removed from are notified
            List<JsonObject> notifications = alpha.waitForNotifications(2).notifications();
            assertEquals("notifications/resources/list_changed", notifications.get(1).getString("method"));
            assertEquals(1, bravo.snapshot().notifications().size());
            assertEquals(null, listSkills(alpha).get("forecast"));
            assertEquals("Forecast", listSkills(bravo).get("forecast"));

            // Removing a skill that is not there sends nothing
            assertNull(skillManager.removeSkill("skill://forecast/SKILL.md", McpServer.DEFAULT));
            assertEquals(2, alpha.snapshot().notifications().size());

            // The name can be used again
            skillManager.newSkill("forecast").setSkillMd(skillMd("forecast", "Another forecast"))
                    .setServerNames(McpServer.DEFAULT).register();
            assertEquals("Another forecast", listSkills(alpha).get("forecast"));
        }
        skillManager.removeSkill("skill://forecast/SKILL.md", McpServer.DEFAULT);
        skillManager.removeSkill("skill://forecast/SKILL.md", "bravo");
    }

    private static McpStreamableTestClient connect(String path) {
        return connect(path, false);
    }

    private static McpStreamableTestClient connect(String path, boolean subsidiarySse) {
        return McpAssured.newStreamableClient()
                .setMcpPath(path)
                .setOpenSubsidiarySse(subsidiarySse)
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect();
    }

    /**
     * @return the descriptions of the listed skills by name, in the order of the listing
     */
    private static Map<String, String> listSkills(McpStreamableTestClient client) {
        Map<String, String> result = new LinkedHashMap<>();
        client.when()
                .message(SkillsTestSupport.newRequest(client, "skills/list", null, false))
                .withAssert(response -> {
                    JsonArray skills = response.getJsonObject("result").getJsonArray("skills");
                    for (int i = 0; i < skills.size(); i++) {
                        JsonObject frontmatter = skills.getJsonObject(i).getJsonObject("frontmatter");
                        result.put(frontmatter.getString("name"), frontmatter.getString("description"));
                    }
                })
                .send()
                .thenAssertResults();
        return result;
    }

    private static String read(McpStreamableTestClient client, String uri) {
        String[] text = new String[1];
        client.when()
                .resourcesRead(uri)
                .withRawAssert(response -> text[0] = response.getJsonObject("result").getJsonArray("contents")
                        .getJsonObject(0).getString("text"))
                .send()
                .thenAssertResults();
        return text[0];
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

}

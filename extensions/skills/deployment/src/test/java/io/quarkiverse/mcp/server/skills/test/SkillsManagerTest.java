package io.quarkiverse.mcp.server.skills.test;

import static io.quarkiverse.mcp.server.skills.test.SkillsTestSupport.sha256;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;

import jakarta.inject.Inject;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.McpServer;
import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.SkillManager.SkillInfo;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * Tests the programmatic {@link SkillManager} API: registration, removal and dynamic skills.
 */
public class SkillsManagerTest extends McpServerTest {

    static final String WEATHER_SKILL_MD = """
            ---
            name: weather
            description: Get the current weather.
            ---

            # Weather

            Use the weather tools.
            """;

    static final String WEATHER_TABLE = "city,temp\nPrague,21\n";

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> root.addClasses(SkillsManagerTest.class, SkillsTestSupport.class));

    @Inject
    SkillManager skillManager;

    @Test
    public void testRegisterAndRemove() {
        // Initially no skills are listed
        assertListedSkills(0);

        // A skill with generated content is declared dynamic - no digests in the manifest
        skillManager.newSkill("dynamic-skill")
                .setSkillMd("""
                        ---
                        name: dynamic-skill
                        description: Generated on the fly.
                        ---

                        # Dynamic

                        Content generated at runtime.
                        """)
                .addFile("data.txt", () -> "dynamic".getBytes(StandardCharsets.UTF_8))
                .setDynamicResources(true)
                .register();

        // A regular skill with a manifest
        SkillInfo weather = skillManager.newSkill("weather")
                .setSkillMd(WEATHER_SKILL_MD)
                .addFile("table.csv", () -> WEATHER_TABLE.getBytes(StandardCharsets.UTF_8))
                .register();
        assertEquals("skill://weather/SKILL.md", weather.uri());
        assertEquals(McpServer.DEFAULT, weather.serverNames().iterator().next());

        assertListedSkills(2);

        try (var client = McpAssured.newStreamableClient()
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect()) {

            // The regular skill carries a manifest computed from the served bytes
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/get",
                            new JsonObject().put("uri", "skill://weather/SKILL.md"), false))
                    .withAssert(response -> {
                        JsonObject skill = response.getJsonObject("result").getJsonObject("skill");
                        assertEquals("skill://weather/SKILL.md", skill.getString("uri"));
                        JsonArray resources = skill.getJsonArray("resources");
                        assertEquals(2, resources.size());
                        assertEquals(sha256(WEATHER_SKILL_MD), resources.getJsonObject(0).getString("digest"));
                        assertEquals(sha256(WEATHER_TABLE), resources.getJsonObject(1).getString("digest"));
                    })
                    .send()
                    .thenAssertResults();

            // The dynamic skill declares "dynamic" resources without digests
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/get",
                            new JsonObject().put("uri", "skill://dynamic-skill/SKILL.md"), false))
                    .withAssert(response -> {
                        JsonObject skill = response.getJsonObject("result").getJsonObject("skill");
                        assertEquals("dynamic", skill.getString("resources"));
                    })
                    .send()
                    .thenAssertResults();

            // A programmatic skill does not publish a size: the content suppliers are not invoked until the file is
            // read, and the content of a dynamic file changes between reads anyway
            client.when()
                    .resourcesList(page -> {
                        var table = page.findByUri("skill://weather/table.csv");
                        assertNull(table.size());
                        assertEquals("table.csv", table.title());
                        assertEquals("A supporting file of the skill [weather].", table.description());
                        assertNull(page.findByUri("skill://dynamic-skill/data.txt").size());
                    })
                    .thenAssertResults();

            // The supporting file of the dynamic skill is still readable
            client.when()
                    .resourcesRead("skill://dynamic-skill/data.txt")
                    .withRawAssert(response -> {
                        JsonObject contents = response.getJsonObject("result").getJsonArray("contents")
                                .getJsonObject(0);
                        assertEquals("dynamic", contents.getString("text"));
                    })
                    .send()
                    .thenAssertResults();
        }

        // The removed skill is no longer listed or readable
        assertNotNull(skillManager.removeSkill("skill://weather/SKILL.md", McpServer.DEFAULT));
        assertNull(skillManager.getSkill("skill://weather/SKILL.md", McpServer.DEFAULT));
        assertListedSkills(1);

        // A duplicate name is rejected
        assertThrows(IllegalArgumentException.class, () -> skillManager.newSkill("dynamic-skill")
                .setSkillMd("""
                        ---
                        name: dynamic-skill
                        description: Duplicate.
                        ---

                        # Duplicate
                        """)
                .register());

        // The frontmatter name must match the registered name
        assertThrows(IllegalArgumentException.class, () -> skillManager.newSkill("weather")
                .setSkillMd(WEATHER_SKILL_MD.replace("name: weather", "name: other"))
                .register());
    }

    private void assertListedSkills(int expected) {
        try (var client = McpAssured.newStreamableClient()
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect()) {
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/list", null, false))
                    .withAssert(response -> {
                        JsonArray skills = response.getJsonObject("result").getJsonArray("skills");
                        assertEquals(expected, skills.size());
                    })
                    .send()
                    .thenAssertResults();
        }
    }

}

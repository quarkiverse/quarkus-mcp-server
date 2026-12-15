package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;

import jakarta.inject.Inject;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * A server configuration that has no {@code skills} configuration entry at all - it is only known because of its
 * transport configuration - serves the skills that are bound to all servers, with the default skills configuration.
 */
public class SkillsServerWithoutConfigTest extends McpServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> {
                root.addClasses(SkillsServerWithoutConfigTest.class, SkillsTestSupport.class);
                SkillsTestSupport.addSkillFixtures(root);
            })
            .overrideConfigKey("quarkus.mcp.server.support-multi-server-bindings", "true")
            .overrideConfigKey("quarkus.mcp.server.http.root-path", "/alpha/mcp")
            // No quarkus.mcp.server.*.skills.* key is set
            .overrideConfigKey("quarkus.mcp.server.bravo.http.root-path", "/bravo/mcp");

    @Inject
    SkillManager skillManager;

    @Test
    public void testServersWithoutSkillsConfig() {
        skillManager.newSkill("weather")
                .setSkillMd("---\nname: weather\ndescription: Weather.\n---\n\n# Weather\n")
                .addFile("table.csv", () -> "a".getBytes(StandardCharsets.UTF_8))
                .register();
        for (String path : List.of("/alpha/mcp", "/bravo/mcp")) {
            try (McpStreamableTestClient client = McpAssured.newStreamableClient()
                    .setMcpPath(path)
                    .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                    .build()
                    .connect()) {
                client.when()
                        .message(SkillsTestSupport.newRequest(client, "skills/list", null, false))
                        .withAssert(response -> {
                            JsonArray skills = response.getJsonObject("result").getJsonArray("skills");
                            assertEquals(List.of("code-review", "summarize", "weather"),
                                    skills.stream().map(JsonObject.class::cast)
                                            .map(skill -> skill.getJsonObject("frontmatter").getString("name"))
                                            .toList(),
                                    path);
                            // The default skills configuration is used
                            assertEquals(300000, response.getJsonObject("result").getInteger("ttlMs"));
                        })
                        .send()
                        .thenAssertResults();
            }
        }
    }

}

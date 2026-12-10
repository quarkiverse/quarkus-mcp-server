package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonObject;

/**
 * A frontmatter field without a value is dropped and a timestamp is served as the string written in the file; the
 * application starts and {@code skills/list} works.
 */
public class SkillsFrontmatterTest extends McpServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> root.addClasses(SkillsTestSupport.class)
                    .addAsResource(new StringAsset("""
                            ---
                            name: odd-yaml
                            description: A skill with unusual YAML values.
                            license:
                            released: 2024-01-31
                            ---

                            # Odd YAML
                            """), "skills/odd-yaml/SKILL.md"));

    @Test
    public void testFrontmatter() {
        try (var client = McpAssured.newStreamableClient()
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect()) {
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/list", null, false))
                    .withAssert(response -> {
                        JsonObject frontmatter = response.getJsonObject("result").getJsonArray("skills")
                                .getJsonObject(0).getJsonObject("frontmatter");
                        assertFalse(frontmatter.containsKey("license"));
                        assertEquals("2024-01-31", frontmatter.getString("released"));
                    })
                    .send()
                    .thenAssertResults();
        }
    }

}

package io.quarkiverse.mcp.server.skills.test.invalid;

import static org.junit.jupiter.api.Assertions.fail;

import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;

/**
 * A classpath skill that is included by a server configuration but not found under the skills classpath root fails
 * the build.
 */
public class SkillIncludeNotFoundTest {

    @RegisterExtension
    public static final QuarkusExtensionTest test = new QuarkusExtensionTest()
            .withApplicationRoot(root -> root.addAsResource(new StringAsset("""
                    ---
                    name: code-review
                    description: Review code using the team's checklist.
                    ---

                    # Code review
                    """), "skills/code-review/SKILL.md"))
            .overrideConfigKey("quarkus.mcp.server.bravo.skills.includes", "code-review,unknown-skill")
            .setExpectedException(IllegalStateException.class, true);

    @Test
    public void test() {
        fail();
    }

}

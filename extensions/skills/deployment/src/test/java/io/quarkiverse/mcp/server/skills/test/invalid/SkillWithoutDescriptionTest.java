package io.quarkiverse.mcp.server.skills.test.invalid;

import static org.junit.jupiter.api.Assertions.fail;

import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;

/**
 * A classpath skill whose {@code SKILL.md} frontmatter does not contain the mandatory {@code description} field fails
 * the build.
 */
public class SkillWithoutDescriptionTest {

    @RegisterExtension
    public static final QuarkusExtensionTest test = new QuarkusExtensionTest()
            .withApplicationRoot(root -> root.addClasses(SkillWithoutDescriptionTest.class)
                    .addAsResource(new StringAsset("""
                            ---
                            name: code-review
                            ---

                            # Code review
                            """), "skills/code-review/SKILL.md"))
            .setExpectedException(IllegalStateException.class, true);

    @Test
    public void test() {
        fail();
    }

}

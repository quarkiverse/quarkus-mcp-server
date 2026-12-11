package io.quarkiverse.mcp.server.skills.test.invalid;

import static org.junit.jupiter.api.Assertions.fail;

import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;

/**
 * A classpath skill whose {@code SKILL.md} frontmatter {@code name} does not match the skill directory name fails the
 * build.
 */
public class SkillNameMismatchTest {

    @RegisterExtension
    public static final QuarkusExtensionTest test = new QuarkusExtensionTest()
            .withApplicationRoot(root -> root.addClasses(SkillNameMismatchTest.class)
                    .addAsResource(new StringAsset("""
                            ---
                            name: code-review
                            description: Review code using the team's checklist.
                            ---

                            # Code review
                            """), "skills/review/SKILL.md"))
            .setExpectedException(IllegalStateException.class, true);

    @Test
    public void test() {
        fail();
    }

}

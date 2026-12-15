package io.quarkiverse.mcp.server.skills.test.invalid;

import static org.junit.jupiter.api.Assertions.fail;

import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;

/**
 * A classpath skill directory without a {@code SKILL.md} file fails the build.
 */
public class SkillWithoutSkillMdTest {

    @RegisterExtension
    public static final QuarkusExtensionTest test = new QuarkusExtensionTest()
            .withApplicationRoot(root -> root.addClasses(SkillWithoutSkillMdTest.class)
                    .addAsResource(new StringAsset("# Checklist\n"), "skills/code-review/references/checklist.md"))
            .setExpectedException(IllegalStateException.class, true);

    @Test
    public void test() {
        fail();
    }

}

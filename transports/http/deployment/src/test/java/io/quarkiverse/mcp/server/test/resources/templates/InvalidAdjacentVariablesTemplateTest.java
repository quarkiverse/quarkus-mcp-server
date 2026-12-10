package io.quarkiverse.mcp.server.test.resources.templates;

import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.ResourceTemplate;
import io.quarkiverse.mcp.server.TextResourceContents;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A resource template whose variables are not separated by a literal is rejected at build time; without a separating
 * literal the split between the two values would be arbitrary.
 */
public class InvalidAdjacentVariablesTemplateTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = new QuarkusExtensionTest()
            .withApplicationRoot(root -> root.addClasses(MyTemplates.class))
            .setExpectedException(IllegalArgumentException.class, true);

    @Test
    public void test() {
        fail();
    }

    public static class MyTemplates {

        @ResourceTemplate(uriTemplate = "file:///{foo}{bar}")
        TextResourceContents template(String foo, String bar) {
            return TextResourceContents.create("file:///foo" + bar, foo + ":" + bar);
        }

    }

}

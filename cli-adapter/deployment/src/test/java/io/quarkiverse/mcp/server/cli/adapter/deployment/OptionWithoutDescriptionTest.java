package io.quarkiverse.mcp.server.cli.adapter.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import jakarta.inject.Inject;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.ToolManager;
import io.quarkiverse.mcp.server.ToolManager.ToolArgument;
import io.quarkus.test.QuarkusExtensionTest;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

public class OptionWithoutDescriptionTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = new QuarkusExtensionTest()
            .withApplicationRoot(root -> root.addClass(MyCommand.class));

    @Inject
    ToolManager toolManager;

    @Test
    public void testArgumentHasEmptyDescription() {
        List<ToolArgument> arguments = toolManager.iterator().next().arguments();
        assertEquals(1, arguments.size());
        assertEquals("name", arguments.get(0).name());
        assertEquals("", arguments.get(0).description());
    }

    @Command(name = "main")
    public static class MyCommand implements Runnable {

        @Option(names = "--name")
        String name;

        @Override
        public void run() {
        }
    }

}

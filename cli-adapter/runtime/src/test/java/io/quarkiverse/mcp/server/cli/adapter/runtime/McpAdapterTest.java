package io.quarkiverse.mcp.server.cli.adapter.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Unmatched;

public class McpAdapterTest {

    @Test
    public void callsDoNotReuseOptionValuesFromPreviousInvocation() {
        TestCommand command = new TestCommand();

        assertEquals("platform=openshift, dryRun=false, unmatched=null",
                call(command, Map.of("--platform", "openshift"), List.of()));
        assertEquals("platform=null, dryRun=false, unmatched=null",
                call(command, Map.of(), List.of()));
        assertEquals("platform=null, dryRun=true, unmatched=[true]",
                call(command, Map.of("--dry-run", "true"), List.of()));
        assertEquals("platform=null, dryRun=true, unmatched=[true]",
                call(command, Map.of("--dry-run", "true"), List.of()));
        assertEquals("platform=null, dryRun=false, unmatched=null",
                call(command, Map.of(), List.of()));
    }

    private static String call(TestCommand command, Map<String, String> options, List<String> arguments) {
        return McpAdapter.callCommand(command, options, arguments).strip();
    }

    @Command(name = "test")
    static class TestCommand implements Runnable {

        @Option(names = "--platform", description = "The platform")
        String platform;

        @Option(names = "--dry-run", description = "Dry run")
        boolean dryRun;

        @Unmatched
        List<String> unmatched;

        @Override
        public void run() {
            System.out.println("platform=" + platform + ", dryRun=" + dryRun + ", unmatched=" + unmatched);
        }
    }
}

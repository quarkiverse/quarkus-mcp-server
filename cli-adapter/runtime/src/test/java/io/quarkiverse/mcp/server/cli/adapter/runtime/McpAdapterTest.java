package io.quarkiverse.mcp.server.cli.adapter.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Unmatched;

public class McpAdapterTest {

    @Test
    public void callsDoNotReuseOptionValuesFromPreviousInvocation() {
        TestCommand command = new TestCommand();
        CommandLine commandLine = new CommandLine(command);

        assertEquals("platform=openshift, dryRun=false, unmatched=null",
                call(commandLine, Map.of("--platform", "openshift"), List.of()));
        assertEquals("platform=null, dryRun=false, unmatched=null",
                call(commandLine, Map.of(), List.of()));
        assertEquals("platform=null, dryRun=true, unmatched=[true]",
                call(commandLine, Map.of("--dry-run", "true"), List.of()));
        assertEquals("platform=null, dryRun=true, unmatched=[true]",
                call(commandLine, Map.of("--dry-run", "true"), List.of()));
        assertEquals("platform=null, dryRun=false, unmatched=null",
                call(commandLine, Map.of(), List.of()));
    }

    @Test
    public void concurrentCallsCaptureOnlyTheirOwnOutput() throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<String> first = executor.submit(() -> call(new CommandLine(new ConcurrentCommand("one", barrier))));
            Future<String> second = executor.submit(() -> call(new CommandLine(new ConcurrentCommand("two", barrier))));
            assertEquals("one", first.get(5, TimeUnit.SECONDS));
            assertEquals("two", second.get(5, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }
    }

    private static String call(CommandLine commandLine) {
        return McpAdapter.callCommand(commandLine, Map.of(), List.of()).strip();
    }

    private static String call(CommandLine commandLine, Map<String, String> options, List<String> arguments) {
        return McpAdapter.callCommand(commandLine, options, arguments).strip();
    }

    @Command(name = "concurrent")
    static class ConcurrentCommand implements Runnable {
        private final String label;
        private final CyclicBarrier barrier;

        ConcurrentCommand(String label, CyclicBarrier barrier) {
            this.label = label;
            this.barrier = barrier;
        }

        @Override
        public void run() {
            try {
                barrier.await(500, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
                // Calls to the same adapter are serialized, so the barrier will time out.
            }
            System.out.println(label);
            try {
                barrier.await(500, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
                // The serialized second call observes the already-broken barrier.
            }
        }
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

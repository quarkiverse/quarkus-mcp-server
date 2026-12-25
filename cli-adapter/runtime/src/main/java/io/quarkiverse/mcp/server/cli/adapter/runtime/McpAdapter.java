package io.quarkiverse.mcp.server.cli.adapter.runtime;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.quarkiverse.mcp.server.ToolCallException;
import io.quarkiverse.mcp.server.stdio.runtime.StdioMcpMessageHandler;
import io.quarkus.arc.Arc;
import io.quarkus.runtime.Quarkus;
import picocli.CommandLine;
import picocli.CommandLine.ExitCode;

public class McpAdapter {

    public static Integer startMcp() {
        PrintStream stdout = System.out;
        try {
            StdioMcpMessageHandler mcpMessageHandler = Arc.requireContainer().instance(StdioMcpMessageHandler.class).get();
            System.setOut(new PrintStream(OutputStream.nullOutputStream()));
            mcpMessageHandler.initialize(stdout);
            Quarkus.waitForExit();
        } catch (Exception e) {
            return ExitCode.SOFTWARE;
        } finally {
            System.setOut(stdout);
        }
        return CommandLine.ExitCode.OK;
    }

    public static String callCommand(Object command, Map<?, ?> opts, List<?> args) {
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ByteArrayOutputStream errBaos = new ByteArrayOutputStream();
        try (PrintStream out = new PrintStream((OutputStream) baos);
                PrintStream err = new PrintStream((OutputStream) errBaos)) {
            System.setOut(out);
            System.setErr(err);
            List<String> executeArguments = new ArrayList<>();
            for (Map.Entry<?, ?> entry : opts.entrySet()) {
                String stringKey = toString(entry.getKey());
                String stringValue = toString(entry.getValue());
                if (stringValue == null || stringValue.isBlank()) {
                    continue;
                }
                executeArguments.add(stringKey);
                executeArguments.add(stringValue);
            }
            for (Object arg : args) {
                String stringArg = toString(arg);
                if (stringArg != null && !stringArg.isBlank()) {
                    executeArguments.add(stringArg);
                }
            }
            int result = new CommandLine(command).execute(executeArguments.toArray(String[]::new));
            out.flush();
            err.flush();
            if (result != CommandLine.ExitCode.OK) {
                throw new ToolCallException(new String(baos.toByteArray()) +
                        "\n" +
                        new String(errBaos.toByteArray()) +
                        "Command failed with exit code: " + result);
            }
            originalErr.writeBytes(errBaos.toByteArray());
            return new String(baos.toByteArray());
        } catch (ToolCallException e) {
            throw e;
        } catch (Exception e) {
            return e.getMessage();
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
    }

    public static String toString(Object obj) {
        if (obj == null) {
            return null;
        } else if (obj instanceof Optional) {
            return ((Optional<?>) obj).map(String::valueOf).orElse("");
        }
        return String.valueOf(obj);
    }
}

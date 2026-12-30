package io.quarkiverse.mcp.server.cli.adapter.deployment;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.inject.Inject;

import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.DotName;
import org.jboss.jandex.FieldInfo;
import org.jboss.jandex.Index;
import org.junit.jupiter.api.Test;

import picocli.CommandLine.Option;

public class CommandUtilTest {

    public static class CommandWithOptions {
        @Option(names = "--json", description = "Output in JSON format.")
        boolean jsonOutput;

        @Option(names = { "-c", "--cluster" }, description = "The cluster name.")
        String clusterNameOrId;

        @Option(names = "-v", description = "Verbose output.")
        boolean verbose;
    }

    public static class CommandWithBooleanOptions {
        @Option(names = "--primitive")
        boolean primitive;

        @Option(names = "--wrapper")
        Boolean wrapper;

        @Option(names = "--optional")
        Optional<Boolean> optional;

        @Option(names = "--array")
        boolean[] array;

        @Option(names = "--no-parameter", arity = "0")
        boolean noParameter;

        @Option(names = "--required-parameter", arity = "1")
        boolean requiredParameter;

        @Option(names = "--optional-parameter", arity = "0..1")
        boolean optionalParameter;

        @Option(names = "--string")
        String string;

        @Option(names = "--optional-string")
        Optional<String> optionalString;
    }

    public static class Simple {
    }

    public static class SimpleBeanWithFieldInjection {
        @Inject
        Simple simple;
    }

    public static class SimpleBeanWithInheritedFieldInjection extends SimpleBeanWithFieldInjection {
    }

    public static class SimpleBeanWithConstructorInjection {
        private final Simple simple;

        public SimpleBeanWithConstructorInjection(Simple simple) {
            this.simple = simple;
        }
    }

    @Test
    public void testSimpleObject() throws Exception {
        Index index = Index.of(Simple.class);
        ClassInfo classInfo = index.getClassByName(DotName.createSimple(Simple.class.getName()));
        assertTrue(CommandUtil.canBeInstantiated(classInfo, index));
    }

    @Test
    public void testClassWithFieldInjection() throws Exception {
        Index index = Index.of(Simple.class, SimpleBeanWithFieldInjection.class);
        ClassInfo classInfo = index.getClassByName(DotName.createSimple(SimpleBeanWithFieldInjection.class.getName()));
        assertFalse(CommandUtil.canBeInstantiated(classInfo, index));
    }

    @Test
    public void testClassWithInheritedFieldInjection() throws Exception {
        Index index = Index.of(Simple.class, SimpleBeanWithFieldInjection.class, SimpleBeanWithInheritedFieldInjection.class);
        ClassInfo classInfo = index.getClassByName(DotName.createSimple(SimpleBeanWithInheritedFieldInjection.class.getName()));
        assertFalse(CommandUtil.canBeInstantiated(classInfo, index));
    }

    @Test
    public void testClassWithConstructorInjection() throws Exception {
        Index index = Index.of(Simple.class, SimpleBeanWithFieldInjection.class);
        ClassInfo classInfo = index.getClassByName(DotName.createSimple(SimpleBeanWithFieldInjection.class.getName()));
        assertFalse(CommandUtil.canBeInstantiated(classInfo, index));
    }

    @Test
    public void shouldFindMaxCommonPrefix() {
        assertEquals("io.quarkiverse.mcp.server.cli.adapter.deployment.",
                CommandUtil.findCommonPrefix(Set.of(
                        "io.quarkiverse.mcp.server.cli.adapter.deployment.CommandUtilTest",
                        "io.quarkiverse.mcp.server.cli.adapter.deployment.MyCommand")));

        assertEquals("", CommandUtil.findCommonPrefix(Set.of(
                "io.quarkiverse.mcp.server.cli.adapter.deployment.CommandUtilTest",
                "io.quarkiverse.mcp.server.cli.adapter.deployment.CommandUtil",
                "org.acme.MyCommand")));
    }

    @Test
    public void testListOptionsShouldUseLongestName() throws Exception {
        Index index = Index.of(CommandWithOptions.class);
        ClassInfo classInfo = index.getClassByName(DotName.createSimple(CommandWithOptions.class.getName()));
        Map<String, FieldInfo> options = CommandUtil.listOptions(classInfo, index);
        assertEquals(3, options.size());
        // Short + long: longest name should be the key
        assertTrue(options.containsKey("--cluster"));
        assertFalse(options.containsKey("-c"));
        assertEquals("clusterNameOrId", options.get("--cluster").name());
        // Single long name
        assertTrue(options.containsKey("--json"));
        assertEquals("jsonOutput", options.get("--json").name());
        // Single short name
        assertTrue(options.containsKey("-v"));
        assertEquals("verbose", options.get("-v").name());
    }

    @Test
    public void testIsFlag() throws Exception {
        Index index = Index.of(CommandWithBooleanOptions.class);
        ClassInfo classInfo = index.getClassByName(DotName.createSimple(CommandWithBooleanOptions.class.getName()));
        Set<String> flags = CommandUtil.listOptions(classInfo, index).entrySet().stream()
                .filter(e -> CommandUtil.isFlag(e.getValue()))
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
        assertEquals(Set.of("--primitive", "--wrapper", "--optional", "--array", "--no-parameter"), flags);
    }

}

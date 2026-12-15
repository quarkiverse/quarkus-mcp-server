package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Map;
import java.util.stream.Stream;

import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.spec.JavaArchive;

import io.quarkiverse.mcp.server.ClientCapability;
import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.InitResult;
import io.quarkiverse.mcp.server.test.McpAssured.McpTestClient;
import io.quarkiverse.mcp.server.test.McpAssured.ServerCapability;
import io.vertx.core.json.JsonObject;

/**
 * Shared helpers for the MCP Skills extension tests.
 */
final class SkillsTestSupport {

    private SkillsTestSupport() {
    }

    /**
     * The client capability declaring the skills extension.
     */
    static final ClientCapability SKILLS_CAPABILITY = new ClientCapability("extensions",
            Map.of(SkillManager.EXTENSION_ID, Map.of()));

    static final String CODE_REVIEW_SKILL_MD = """
            ---
            name: code-review
            description: Review code using the team's checklist.
            license: MIT
            ---

            # Code review

            Read `references/checklist.md`, then review the diff.
            """;

    static final String CODE_REVIEW_CHECKLIST = """
            # Review checklist

            Check correctness, tests, and compatibility.
            """;

    static final String SUMMARIZE_SKILL_MD = """
            ---
            name: summarize
            description: Summarize the given text.
            ---

            # Summarize

            Summarize the input text.
            """;

    /**
     * Adds two classpath skills: {@code code-review} (with a supporting file) and {@code summarize}.
     * <p>
     * The {@code code-review} skill also contains a hidden file and a hidden directory, which are not a part of a
     * skill and must never be served.
     */
    static void addSkillFixtures(JavaArchive root) {
        root.addAsResource(new StringAsset(CODE_REVIEW_SKILL_MD), "skills/code-review/SKILL.md")
                .addAsResource(new StringAsset(CODE_REVIEW_CHECKLIST),
                        "skills/code-review/references/checklist.md")
                .addAsResource(new StringAsset("TOKEN=s3cr3t\n"), "skills/code-review/.env")
                .addAsResource(new StringAsset("[remote \"origin\"]\n"), "skills/code-review/.git/config")
                .addAsResource(new StringAsset(SUMMARIZE_SKILL_MD), "skills/summarize/SKILL.md");
    }

    /**
     * Writes the given content to the given file, creating the parent directories if needed.
     */
    static void write(Path file, String content) {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(file, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to write " + file, e);
        }
    }

    /**
     * Creates a symbolic link to the given target, creating the parent directories of the link if needed. An existing
     * link or file is replaced.
     *
     * @return {@code false} if symbolic links cannot be created, e.g. on Windows without the required privilege
     */
    static boolean createSymbolicLink(Path link, Path target) {
        try {
            Path parent = link.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.deleteIfExists(link);
            Files.createSymbolicLink(link, target.toAbsolutePath());
            return true;
        } catch (IOException | UnsupportedOperationException e) {
            return false;
        }
    }

    /**
     * Deletes the given directory and everything below it. Does nothing if the directory does not exist.
     */
    static void deleteRecursively(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.delete(path);
                } catch (IOException e) {
                    throw new UncheckedIOException("Unable to delete " + path, e);
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to delete " + dir, e);
        }
    }

    /**
     * @return the {@code sha256:<hex>} digest of the UTF-8 bytes of the given content
     */
    static String sha256(String content) {
        try {
            return "sha256:" + HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static int size(String content) {
        return content.getBytes(StandardCharsets.UTF_8).length;
    }

    /**
     * @return the given path in a form usable as a config value; the platform-specific separators must not leak into
     *         a config value, where a backslash is treated as an escape character and gets stripped (e.g. on Windows,
     *         {@code target\\skills-test} would become {@code targetskillstest})
     */
    static String configPath(Path path) {
        return path.toString().replace('\\', '/');
    }

    /**
     * @return the {@code io.modelcontextprotocol/clientCapabilities} object declaring the skills extension
     */
    static JsonObject skillsClientCapabilities() {
        return new JsonObject().put("extensions",
                new JsonObject().put(SkillManager.EXTENSION_ID, new JsonObject()));
    }

    static JsonObject newRequest(McpTestClient<?, ?> client, String method, JsonObject params, boolean stateless) {
        JsonObject request = client.newRequest(method);
        if (params != null) {
            request.put("params", params);
        }
        if (stateless) {
            McpAssured.injectStatelessMeta(request, skillsClientCapabilities());
        }
        return request;
    }

    /**
     * Asserts that the {@code resources} capability and the skills extension with {@code directoryRead: true} are
     * advertised.
     */
    static void assertSkillsAdvertised(InitResult initResult) {
        assertNotNull(initResult.capabilities().stream()
                .filter(c -> c.name().equals("resources"))
                .findFirst()
                .orElse(null), "The resources capability should be advertised");
        ServerCapability extensions = initResult.capabilities().stream()
                .filter(c -> c.name().equals("extensions"))
                .findFirst()
                .orElse(null);
        assertNotNull(extensions, "The extensions capability should be advertised");
        assertEquals(Map.of("directoryRead", true), extensions.properties().get(SkillManager.EXTENSION_ID));
    }

}

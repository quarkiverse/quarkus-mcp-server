package io.quarkiverse.mcp.server.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.Locale;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import io.quarkiverse.mcp.server.CacheScope;
import io.quarkiverse.mcp.server.Content;
import io.quarkiverse.mcp.server.ElicitationResponse.Action;
import io.quarkiverse.mcp.server.ImageContent;
import io.quarkiverse.mcp.server.McpLog.LogLevel;
import io.quarkiverse.mcp.server.Role;
import io.quarkiverse.mcp.server.TextContent;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * Makes sure that the protocol values written to and parsed from the wire do not depend on the JVM default locale.
 * <p>
 * Some locales define special case mapping rules, e.g. in Turkish and Azerbaijani {@code I} is lower-cased to
 * {@code ı} (U+0131) and {@code i} is upper-cased to {@code İ} (U+0130), so a locale-sensitive conversion would
 * produce values that are not defined by the MCP schema.
 *
 * @see <a href="https://github.com/quarkiverse/quarkus-mcp-server/issues/1182">Issue 1182</a>
 */
public class DefaultLocaleProtocolTest {

    /**
     * Turkish and Azerbaijani map {@code I}/{@code i} to {@code ı}/{@code İ}, Lithuanian defines special titlecase
     * rules, English is the control locale without special rules.
     */
    private static final String[] LOCALE_TAGS = { "tr-TR", "az-AZ", "lt-LT", "en-US" };

    static Stream<String> locales() {
        return Stream.of(LOCALE_TAGS);
    }

    private final Locale originalLocale = Locale.getDefault();

    private void withDefaultLocale(String languageTag, Runnable test) {
        Locale.setDefault(Locale.forLanguageTag(languageTag));
        try {
            test.run();
        } finally {
            Locale.setDefault(originalLocale);
        }
    }

    @ParameterizedTest
    @MethodSource("locales")
    public void testRole(String languageTag) {
        withDefaultLocale(languageTag, () -> {
            assertEquals("assistant", Role.ASSISTANT.getName());
            assertEquals("user", Role.USER.getName());
        });
    }

    @ParameterizedTest
    @MethodSource("locales")
    public void testCacheScope(String languageTag) {
        withDefaultLocale(languageTag, () -> {
            assertEquals("public", CacheScope.PUBLIC.getName());
            assertEquals("private", CacheScope.PRIVATE.getName());
        });
    }

    @ParameterizedTest
    @MethodSource("locales")
    public void testContentType(String languageTag) {
        withDefaultLocale(languageTag, () -> {
            assertEquals("text", new TextContent("foo").getType());
            assertEquals("image", new ImageContent("foo", "image/png").getType());
        });
    }

    @ParameterizedTest
    @MethodSource("locales")
    public void testLogNotificationLevel(String languageTag) {
        withDefaultLocale(languageTag, () -> {
            JsonObject log = Messages.newLog(LogLevel.INFO, "test:foo", "bar");
            assertEquals("info", log.getString("level"));
        });
    }

    @ParameterizedTest
    @MethodSource("locales")
    public void testParseLogLevel(String languageTag) {
        withDefaultLocale(languageTag, () -> {
            assertEquals(LogLevel.INFO, LogLevel.from("info"));
            assertEquals(LogLevel.NOTICE, LogLevel.from("notice"));
            assertEquals(LogLevel.CRITICAL, LogLevel.from("critical"));
        });
    }

    @ParameterizedTest
    @MethodSource("locales")
    public void testParseContentType(String languageTag) {
        withDefaultLocale(languageTag, () -> {
            Content content = Contents.parseContent(new JsonObject()
                    .put("type", "image")
                    .put("data", "foo")
                    .put("mimeType", "image/png"));
            assertInstanceOf(ImageContent.class, content);
        });
    }

    @ParameterizedTest
    @MethodSource("locales")
    public void testParseAnnotationsAudience(String languageTag) {
        withDefaultLocale(languageTag, () -> {
            Content.Annotations annotations = Contents.parseAnnotations(new JsonObject()
                    .put("annotations", new JsonObject()
                            .put("audience", new JsonArray().add("assistant"))));
            assertEquals(Role.ASSISTANT, annotations.audience().get(0));
        });
    }

    @ParameterizedTest
    @MethodSource("locales")
    public void testParseElicitationAction(String languageTag) {
        withDefaultLocale(languageTag, () -> {
            InputResponsesImpl responses = InputResponsesImpl.from(new JsonObject()
                    .put("inputResponses", new JsonObject()
                            .put("myKey", new JsonObject()
                                    .put("action", "decline")
                                    .put("content", new JsonObject()))));
            assertEquals(Action.DECLINE, responses.getElicitationResponse("myKey").action());
        });
    }

}

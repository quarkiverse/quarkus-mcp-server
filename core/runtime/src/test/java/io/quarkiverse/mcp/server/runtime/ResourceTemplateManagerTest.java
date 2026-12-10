package io.quarkiverse.mcp.server.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import io.quarkiverse.mcp.server.runtime.ResourceTemplateManagerImpl.VariableMatcher;

public class ResourceTemplateManagerTest {

    @Test
    public void testCreateMatcherFromUriTemplate() {
        assertVariableMatcher("file:///{foo}", "file:///bar", Map.of("foo", "bar"));
        assertVariableMatcher("file:///{foo}/{bar}/baz", "file:///alpha/bravo/baz", Map.of("foo", "alpha", "bar", "bravo"));

    }

    @Test
    public void testLiteralsAreNotInterpreted() {
        // A literal must be matched literally and must not act as a quantifier or a wildcard
        VariableMatcher matcher = ResourceTemplateManagerImpl.createMatcherFromUriTemplate("file:///{foo}+{bar}");
        assertTrue(matcher.matches("file:///abc+def"));
        assertEquals(Map.of("foo", "abc", "bar", "def"), matcher.matchVariables("file:///abc+def"));
        assertFalse(matcher.matches("file:///abcdef"));

        VariableMatcher dot = ResourceTemplateManagerImpl.createMatcherFromUriTemplate("file:///{foo}.txt");
        assertTrue(dot.matches("file:///bar.txt"));
        // The '.' must not match an arbitrary character
        assertFalse(dot.matches("file:///barXtxt"));
    }

    @Test
    public void testLastVariableMaySpanTheSeparator() {
        // The last variable extends to the end of the URI, so a dotted value is still captured
        VariableMatcher matcher = ResourceTemplateManagerImpl.createMatcherFromUriTemplate("file:///{name}.txt");
        assertEquals(Map.of("name", "my.nested.name"), matcher.matchVariables("file:///my.nested.name.txt"));
    }

    @Test
    public void testVariableEndsAtFirstOccurrenceOfFollowingLiteral() {
        VariableMatcher matcher = ResourceTemplateManagerImpl.createMatcherFromUriTemplate("file:///{a}-{b}");
        assertEquals(Map.of("a", "alpha", "b", "bravo-charlie"), matcher.matchVariables("file:///alpha-bravo-charlie"));
        // A multi-character literal is matched as a whole
        VariableMatcher multi = ResourceTemplateManagerImpl.createMatcherFromUriTemplate("file:///{a}-x-{b}");
        assertEquals(Map.of("a", "a-y", "b", "b"), multi.matchVariables("file:///a-y-x-b"));
    }

    @Test
    public void testVariableMustNotBeEmptyOrSpanSlash() {
        VariableMatcher matcher = ResourceTemplateManagerImpl.createMatcherFromUriTemplate("file:///{a}-{b}");
        // Empty values
        assertFalse(matcher.matches("file:///-bravo"));
        assertFalse(matcher.matches("file:///alpha-"));
        // A value must not span a '/'
        assertFalse(matcher.matches("file:///alpha/bravo-charlie"));
        assertTrue(matcher.matchVariables("file:///alpha/bravo-charlie").isEmpty());
    }

    @Test
    public void testNoMatch() {
        VariableMatcher matcher = ResourceTemplateManagerImpl.createMatcherFromUriTemplate("file:///{foo}/baz");
        assertFalse(matcher.matches("http:///bar/baz"));
        assertFalse(matcher.matches("file:///bar/bazinga"));
        assertFalse(matcher.matches("file:///"));
        assertFalse(matcher.matches(null));
        assertTrue(matcher.matchVariables("http:///bar/baz").isEmpty());
    }

    @Test
    public void testSeparatorNotFoundForMiddleVariable() {
        // The terminating literal of the first variable does not occur in the URI at all
        VariableMatcher matcher = ResourceTemplateManagerImpl.createMatcherFromUriTemplate("file:///{a}-{b}-{c}");
        assertFalse(matcher.matches("file:///alpha.bravo.charlie"));
        assertTrue(matcher.matchVariables("file:///alpha.bravo.charlie").isEmpty());
    }

    @Test
    public void testTemplateWithoutVariables() {
        VariableMatcher matcher = ResourceTemplateManagerImpl.createMatcherFromUriTemplate("file:///baz");
        assertTrue(matcher.matches("file:///baz"));
        assertTrue(matcher.matchVariables("file:///baz").isEmpty());
        assertFalse(matcher.matches("file:///bazinga"));
    }

    /**
     * A conformant URI is ASCII, so a supplementary character reaches the server percent-encoded. The URI is however
     * taken verbatim from the JSON payload and never validated, so a client may well send one unencoded. Matching
     * works on UTF-16 code units, hence these cases.
     */
    @Test
    public void testSupplementaryCharacters() {
        // U+1F600 and U+1F4C1 are each a surrogate pair in UTF-16
        String grin = "😀";
        String folder = "📁";

        // A value made of supplementary characters must be captured whole
        VariableMatcher matcher = ResourceTemplateManagerImpl.createMatcherFromUriTemplate("file:///{name}.txt");
        assertEquals(Map.of("name", grin + folder), matcher.matchVariables("file:///" + grin + folder + ".txt"));

        // A single supplementary character is two code units, so the value must not be considered empty
        VariableMatcher two = ResourceTemplateManagerImpl.createMatcherFromUriTemplate("file:///{a}-{b}");
        assertEquals(Map.of("a", grin, "b", folder), two.matchVariables("file:///" + grin + "-" + folder));

        // A supplementary character used as the separator must only match a whole surrogate pair
        VariableMatcher emojiSeparator = ResourceTemplateManagerImpl
                .createMatcherFromUriTemplate("file:///{a}" + grin + "{b}");
        assertEquals(Map.of("a", folder, "b", "bravo"),
                emojiSeparator.matchVariables("file:///" + folder + grin + "bravo"));
        assertFalse(emojiSeparator.matches("file:///alpha" + folder + "bravo"));
    }

    @Test
    public void testAdjacentVariablesRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> ResourceTemplateManagerImpl.createMatcherFromUriTemplate("file:///{foo}{bar}"));
    }

    /**
     * A template with several variables separated by a literal other than {@code /} used to be compiled into a regular
     * expression in which every variable could end at any separator. A long URI that did not match forced the engine
     * through all of those splits, which took seconds for a few hundred characters. Matching is now a single pass, so
     * even a very long URI is rejected immediately.
     */
    @Test
    @Timeout(10)
    public void testLongNonMatchingUriIsRejectedQuickly() {
        VariableMatcher matcher = ResourceTemplateManagerImpl.createMatcherFromUriTemplate("file:///{a}-{b}-{c}-{d}-{e}");
        assertTrue(matcher.matches("file:///a-b-c-d-e"));
        // Ends with '/', so no value can be bound to 'e'
        assertFalse(matcher.matches("file:///" + "a-".repeat(100_000) + "/"));
        assertFalse(matcher.matches("file:///" + "a".repeat(200_000)));
        // All variables but the last one bind, then the last one spans a '/', so the whole URI is scanned first
        assertFalse(matcher.matches("file:///a-b-c-d-" + "x".repeat(50_000) + "/"));
    }

    private void assertVariableMatcher(String uriTemplate, String uri, Map<String, String> expectedVars) {
        VariableMatcher matcher = ResourceTemplateManagerImpl.createMatcherFromUriTemplate(uriTemplate);
        assertTrue(expectedVars.keySet().containsAll(matcher.variables()));
        assertTrue(matcher.matches(uri));
        Map<String, String> matchedVars = matcher.matchVariables(uri);
        assertEquals(expectedVars, matchedVars);
    }

}

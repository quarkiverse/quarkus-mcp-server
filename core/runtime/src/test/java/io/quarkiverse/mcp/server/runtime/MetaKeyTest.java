package io.quarkiverse.mcp.server.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import io.quarkiverse.mcp.server.MetaKey;

public class MetaKeyTest {

    @Test
    public void testIsValidName() {
        assertFalse(MetaKey.isValidName(null));
        assertFalse(MetaKey.isValidName(""));
        assertFalse(MetaKey.isValidName("\n"));
        assertTrue(MetaKey.isValidName("foo.bar.baz"));
        assertTrue(MetaKey.isValidName("foo_bar-baz"));
        assertFalse(MetaKey.isValidName("_foo"));
        assertFalse(MetaKey.isValidName("foo-"));
        assertFalse(MetaKey.isValidName("[foo]"));
        assertFalse(MetaKey.isValidName("foo bar"));
        assertTrue(MetaKey.isValidName("v"));
        assertTrue(MetaKey.isValidName("7"));
        assertFalse(MetaKey.isValidName("-"));
        assertFalse(MetaKey.isValidName("_"));
    }

    @Test
    public void testIsValidPrefix() {
        assertFalse(MetaKey.isValidPrefix(null));
        assertFalse(MetaKey.isValidPrefix(""));
        assertFalse(MetaKey.isValidPrefix("\n"));
        assertTrue(MetaKey.isValidPrefix("foo/"));
        assertFalse(MetaKey.isValidPrefix("1foo"));
        assertFalse(MetaKey.isValidPrefix("-foo"));
        assertFalse(MetaKey.isValidPrefix(".foo"));
        assertFalse(MetaKey.isValidPrefix("foo bar"));
        assertTrue(MetaKey.isValidPrefix("foo.bar-bar.baz/"));
        assertTrue(MetaKey.isValidPrefix("foo-bar.baz/"));
        assertTrue(MetaKey.isValidPrefix("x/"));
        assertTrue(MetaKey.isValidPrefix("x.example/"));
        assertTrue(MetaKey.isValidPrefix("com.example.a/"));
        assertFalse(MetaKey.isValidPrefix("1/"));
        assertFalse(MetaKey.isValidPrefix("a..b/"));
        assertFalse(MetaKey.isValidPrefix("a-.b/"));
    }

    @Test
    public void testFrom() {
        MetaKey k = MetaKey.from("foo-bar.baz/name");
        assertEquals("foo-bar.baz/", k.prefix());
        assertEquals("name", k.name());
        assertEquals("foo-bar.baz/name", k.toString());

        MetaKey singleChar = MetaKey.from("com.example/v");
        assertEquals("com.example/", singleChar.prefix());
        assertEquals("v", singleChar.name());
        assertEquals("com.example/v", singleChar.toString());

        MetaKey simple = MetaKey.from("myKey");
        assertEquals("myKey", simple.name());
        assertEquals("myKey", simple.toString());

        assertThrows(IllegalArgumentException.class, () -> MetaKey.from(null));
        assertThrows(IllegalArgumentException.class, () -> MetaKey.from(""));
    }

    @Test
    public void testEmptyNameWithPrefix() {
        MetaKey key = MetaKey.from("com.example/");
        assertEquals("com.example/", key.prefix());
        assertEquals("", key.name());
        assertEquals("com.example/", key.toString());
        assertEquals(key, MetaKey.of("", "com", "example"));
    }

    @Test
    public void testOf() {
        assertEquals("name", MetaKey.of("name").toString());
        assertEquals("foo.bar/name", new MetaKey("foo.bar/", "name").toString());
        assertEquals("foo.bar/name", MetaKey.of("name", "foo", "bar").toString());
    }

    @Test
    public void testIllegalArguments() {
        assertThrows(IllegalArgumentException.class, () -> MetaKey.of(""));
        assertThrows(IllegalArgumentException.class, () -> new MetaKey(null, ""));
        assertThrows(IllegalArgumentException.class, () -> MetaKey.from("com.example/ "));
        assertThrows(IllegalArgumentException.class, () -> MetaKey.from("/"));
        assertEquals("name must not be null",
                assertThrows(IllegalArgumentException.class, () -> new MetaKey("foo.bar/", null)).getMessage());
        assertEquals("name -foo is not valid",
                assertThrows(IllegalArgumentException.class, () -> new MetaKey("foo.bar/", "-foo")).getMessage());
        assertEquals("prefix 1foo is not valid",
                assertThrows(IllegalArgumentException.class, () -> new MetaKey("1foo", "foo")).getMessage());
    }

}

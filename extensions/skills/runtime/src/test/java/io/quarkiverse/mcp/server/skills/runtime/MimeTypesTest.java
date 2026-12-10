package io.quarkiverse.mcp.server.skills.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

public class MimeTypesTest {

    @Test
    public void testExtension() {
        assertEquals("text/markdown", MimeTypes.of("SKILL.md"));
        assertEquals("text/markdown", MimeTypes.of("references/checklist.md"));
        assertEquals("application/yaml", MimeTypes.of("config.yml"));
        assertEquals("application/toml", MimeTypes.of("pyproject.toml"));
        assertEquals("image/png", MimeTypes.of("assets/diagram.png"));
        // The extension is matched regardless of its case
        assertEquals("image/jpeg", MimeTypes.of("assets/PHOTO.JPG"));
    }

    @Test
    public void testScriptsAndSourcesAreTextual() {
        // The files a skill actually ships must not be served as a base64-encoded blob
        for (String path : new String[] { "scripts/deploy.sh", "scripts/build.py", "src/Main.java", "query.sql",
                "main.go", "lib.rs", "app.ts", "setup.bat", "run.ps1", "fix.patch", "build.gradle",
                "app.properties", "server.conf", "output.log", "main.tf" }) {
            String mimeType = MimeTypes.of(path);
            assertTrue(MimeTypes.isTextual(mimeType), () -> path + " resolved to " + mimeType);
        }
    }

    @Test
    public void testWellKnownNameWithoutExtension() {
        assertEquals("text/plain", MimeTypes.of("Dockerfile"));
        assertEquals("text/plain", MimeTypes.of("scripts/Makefile"));
        assertEquals("text/plain", MimeTypes.of("LICENSE"));
        // The part preceding the first dot is matched too
        assertEquals("text/plain", MimeTypes.of("Dockerfile.dev"));
        // An extension that is known wins over the name
        assertEquals("image/png", MimeTypes.of("license.png"));
    }

    @Test
    public void testDotFile() {
        // A leading dot starts a file name, it is not an extension separator
        assertEquals("text/plain", MimeTypes.of(".gitignore"));
        assertEquals("text/plain", MimeTypes.of(".editorconfig"));
        assertEquals("text/plain", MimeTypes.of("scripts/.env.local"));
        // ...but a known extension still wins
        assertEquals("application/json", MimeTypes.of(".eslintrc.json"));
    }

    @Test
    public void testUnknown() {
        assertEquals("application/octet-stream", MimeTypes.of("data.bin"));
        assertEquals("application/octet-stream", MimeTypes.of("model.safetensors"));
        assertEquals("application/octet-stream", MimeTypes.of("archive"));
        // A directory in the path must not be mistaken for an extension
        assertEquals("application/octet-stream", MimeTypes.of("scripts.d/run"));
    }

    @Test
    public void testIsTextual() {
        assertTrue(MimeTypes.isTextual("text/plain"));
        assertTrue(MimeTypes.isTextual("text/x-shellscript"));
        assertTrue(MimeTypes.isTextual("application/json"));
        assertTrue(MimeTypes.isTextual("application/toml"));
        assertTrue(MimeTypes.isTextual("image/svg+xml"));
        assertFalse(MimeTypes.isTextual("application/octet-stream"));
        assertFalse(MimeTypes.isTextual("image/png"));
        assertFalse(MimeTypes.isTextual(null));
    }

}

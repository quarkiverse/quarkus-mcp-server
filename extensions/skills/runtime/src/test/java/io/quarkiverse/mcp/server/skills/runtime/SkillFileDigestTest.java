package io.quarkiverse.mcp.server.skills.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.quarkiverse.mcp.server.skills.runtime.SkillFile.ByteLoader;
import io.quarkiverse.mcp.server.skills.runtime.SkillFile.FsByteLoader;

public class SkillFileDigestTest {

    @TempDir
    Path dir;

    @Test
    public void testStreamedDigestOfLargeFile() throws Exception {
        // Larger than the chunk of the streaming digest and not a multiple of it
        byte[] bytes = new byte[3 * 64 * 1024 + 123];
        new Random(42).nextBytes(bytes);
        Path file = dir.resolve("big.bin");
        Files.write(file, bytes);
        SkillFile skillFile = SkillFile.of("demo", "big.bin", "application/octet-stream", false, new FsByteLoader(file));
        assertEquals("sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),
                skillFile.digest());
        assertEquals(bytes.length, skillFile.size());
    }

    @Test
    public void testManifestIsAdoptedOnlyForTheSameState() throws Exception {
        Path file = dir.resolve("a.txt");
        Files.writeString(file, "one");
        CountingLoader first = new CountingLoader(new FsByteLoader(file));
        SkillFile previous = SkillFile.of("demo", "a.txt", "text/plain", false, first);
        String digest = previous.digest();
        assertEquals(1, first.digests.get());

        // The file did not change: the new registration reuses the digest
        CountingLoader second = new CountingLoader(new FsByteLoader(file));
        SkillFile same = SkillFile.of("demo", "a.txt", "text/plain", false, second);
        same.adoptManifestFrom(previous);
        assertEquals(digest, same.digest());
        assertEquals(0, second.digests.get());

        // The file changed after the previous registration: the digest is computed again
        Files.writeString(file, "two!");
        CountingLoader third = new CountingLoader(new FsByteLoader(file));
        SkillFile changed = SkillFile.of("demo", "a.txt", "text/plain", false, third);
        changed.adoptManifestFrom(previous);
        assertEquals("sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("two!".getBytes())),
                changed.digest());
        assertEquals(1, third.digests.get());
    }

    static class CountingLoader implements ByteLoader {

        final ByteLoader delegate;
        final AtomicInteger digests = new AtomicInteger();

        CountingLoader(ByteLoader delegate) {
            this.delegate = delegate;
        }

        @Override
        public byte[] load() throws IOException {
            return delegate.load();
        }

        @Override
        public SkillFile.Digested digest() throws IOException {
            digests.incrementAndGet();
            return delegate.digest();
        }

        @Override
        public Object cacheKey() {
            return delegate.cacheKey();
        }

        @Override
        public Object registeredKey() {
            return delegate.registeredKey();
        }
    }

}

package io.quarkiverse.mcp.server.skills.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.function.Supplier;

import io.quarkiverse.mcp.server.skills.SkillManager;

/**
 * A single file of a skill.
 * <p>
 * The manifest entry (SHA-256 digest and byte size) is computed lazily from the served bytes and cached; for files on the
 * filesystem the cache is invalidated when the modification time or size of the file changes.
 */
final class SkillFile implements SkillManager.SkillResourceInfo {

    private final String path;
    private final String uri;
    private final String mimeType;
    private final boolean dynamic;
    private final ByteLoader loader;

    private record CachedManifest(Object cacheKey, String digest, long size) {
    }

    private CachedManifest cachedManifest;

    private SkillFile(String path, String uri, String mimeType, boolean dynamic, ByteLoader loader) {
        this.path = path;
        this.uri = uri;
        this.mimeType = mimeType;
        this.dynamic = dynamic;
        this.loader = loader;
    }

    static SkillFile of(String skillName, String path, String mimeType, boolean dynamic, ByteLoader loader) {
        return new SkillFile(path, SkillUris.fileUri(skillName, path), mimeType, dynamic, loader);
    }

    /**
     * Loads the bytes served to clients via {@code resources/read}.
     */
    byte[] load() {
        try {
            return loader.load();
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read the skill file " + path, e);
        }
    }

    String path() {
        return path;
    }

    @Override
    public String uri() {
        return uri;
    }

    @Override
    public String mimeType() {
        return mimeType;
    }

    @Override
    public String digest() {
        return dynamic ? null : manifest().digest();
    }

    @Override
    public long size() {
        return dynamic ? -1 : manifest().size();
    }

    private synchronized CachedManifest manifest() {
        Object cacheKey = loader.cacheKey();
        if (cachedManifest != null && Objects.equals(cachedManifest.cacheKey(), cacheKey)) {
            return cachedManifest;
        }
        byte[] bytes = load();
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
        CachedManifest manifest = new CachedManifest(cacheKey,
                "sha256:" + HexFormat.of().formatHex(digest.digest(bytes)), bytes.length);
        this.cachedManifest = manifest;
        return manifest;
    }

    interface ByteLoader {

        /**
         * @return the bytes served to clients
         */
        byte[] load() throws IOException;

        /**
         * @return a key that changes when the loaded bytes change, used to invalidate the cached manifest entry
         */
        Object cacheKey();

    }

    static final class ClasspathByteLoader implements ByteLoader {

        private final ClassLoader classLoader;
        private final String location;

        ClasspathByteLoader(ClassLoader classLoader, String location) {
            this.classLoader = classLoader;
            this.location = location;
        }

        @Override
        public byte[] load() throws IOException {
            try (InputStream in = classLoader.getResourceAsStream(location)) {
                if (in == null) {
                    throw new IOException("Classpath resource not found: " + location);
                }
                return in.readAllBytes();
            }
        }

        @Override
        public Object cacheKey() {
            // Classpath resources are immutable
            return location;
        }

    }

    static final class FsByteLoader implements ByteLoader {

        private final Path file;

        record CacheKey(long lastModified, long size) {
        }

        FsByteLoader(Path file) {
            this.file = file;
        }

        @Override
        public byte[] load() throws IOException {
            return Files.readAllBytes(file);
        }

        @Override
        public Object cacheKey() {
            try {
                return new CacheKey(Files.getLastModifiedTime(file).toMillis(), Files.size(file));
            } catch (IOException e) {
                // The file may have been removed; the load attempt will produce a meaningful error
                return null;
            }
        }

    }

    /**
     * The bytes of a programmatically registered file are loaded at most once, so that the computed digest always matches
     * the served bytes.
     */
    static final class SuppliedByteLoader implements ByteLoader {

        private final Supplier<byte[]> supplier;
        private byte[] bytes;

        SuppliedByteLoader(Supplier<byte[]> supplier) {
            this.supplier = supplier;
        }

        @Override
        public synchronized byte[] load() {
            if (bytes == null) {
                bytes = Objects.requireNonNull(supplier.get(),
                        "The content supplier of a skill file must not return null");
            }
            return bytes;
        }

        @Override
        public Object cacheKey() {
            return Boolean.TRUE;
        }

    }

}

package io.quarkiverse.mcp.server.skills.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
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
 * filesystem the cache is invalidated when the file changes, see {@link FsByteLoader.Fingerprint}.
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

    /**
     * Unlike {@link #size()}, this method never loads the bytes, so it can be used when the file is registered as a
     * resource. The content of a dynamic file changes between reads, so its size is never known in advance.
     *
     * @return the number of bytes served, or {@link SkillLimits#UNKNOWN_SIZE} if it is not known cheaply
     */
    long sizeHint() {
        return dynamic ? SkillLimits.UNKNOWN_SIZE : loader.sizeHint();
    }

    /**
     * @return a value that is equal to the value returned for the file with the same content, as it was when the file was
     *         registered; unlike the cache key it is not refreshed from the filesystem
     */
    Object registeredFingerprint() {
        return loader.registeredKey();
    }

    private synchronized CachedManifest manifest() {
        Object cacheKey = loader.cacheKey();
        if (cachedManifest != null && Objects.equals(cachedManifest.cacheKey(), cacheKey)) {
            return cachedManifest;
        }
        Digested digested;
        try {
            digested = loader.digest();
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read the skill file " + path, e);
        }
        CachedManifest manifest = new CachedManifest(cacheKey, digested.digest(), digested.size());
        this.cachedManifest = manifest;
        return manifest;
    }

    /**
     * Reuses the manifest computed for the previous registration of the file, so that a skill that is replaced because
     * of one changed file does not have all of its digests computed again. The manifest is only valid if it was computed
     * from the very same state of the file: the state at the registration of both files must be equal.
     */
    synchronized void adoptManifestFrom(SkillFile previous) {
        if (dynamic || previous.dynamic || cachedManifest != null) {
            return;
        }
        Object key = loader.registeredKey();
        if (key == null || !key.equals(previous.loader.registeredKey())) {
            return;
        }
        CachedManifest manifest;
        synchronized (previous) {
            manifest = previous.cachedManifest;
        }
        // The key of the manifest is checked against the current state of the file when it is used
        if (manifest != null) {
            this.cachedManifest = manifest;
        }
    }

    /**
     * @param digest {@code sha256:<hex>}
     * @param size the number of bytes
     */
    record Digested(String digest, long size) {
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static String format(MessageDigest digest) {
        return "sha256:" + HexFormat.of().formatHex(digest.digest());
    }

    interface ByteLoader {

        /**
         * @return the bytes served to clients
         */
        byte[] load() throws IOException;

        /**
         * Computes the digest of the bytes served to clients. The default implementation loads the bytes; a loader that
         * can read the content incrementally should override it, so that a large file is not held in memory.
         */
        default Digested digest() throws IOException {
            byte[] bytes = load();
            MessageDigest digest = sha256();
            digest.update(bytes);
            return new Digested(format(digest), bytes.length);
        }

        /**
         * @return a key that changes when the loaded bytes change, used to invalidate the cached manifest entry
         */
        Object cacheKey();

        /**
         * @return the key as it was when the loader was created
         */
        default Object registeredKey() {
            return cacheKey();
        }

        /**
         * Unlike {@link SkillFile#size()}, this method must not load the bytes.
         *
         * @return the number of bytes served, or {@link SkillLimits#UNKNOWN_SIZE} if it is not known cheaply
         */
        default long sizeHint() {
            return SkillLimits.UNKNOWN_SIZE;
        }

    }

    static final class ClasspathByteLoader implements ByteLoader {

        private final ClassLoader classLoader;
        private final String location;
        // Recorded at build time; a classpath resource cannot change at runtime
        private final long size;

        ClasspathByteLoader(ClassLoader classLoader, String location, long size) {
            this.classLoader = classLoader;
            this.location = location;
            this.size = size;
        }

        @Override
        public long sizeHint() {
            return size;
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

    /**
     * Loads the bytes of a file that lives inside a skill directory.
     * <p>
     * A symbolic link is never read: the file was a regular file when the skill directory was scanned, but a skill
     * directory is not under the control of the application and the file may have been replaced by a link to any file
     * readable by the application in the meantime.
     */
    static final class FsByteLoader implements ByteLoader {

        private final Path file;
        private final Fingerprint registered;

        /**
         * Identifies the state of a file without reading its content. Any write changes the size, the modification time
         * or the change time of the file, and a file that is replaced has a different file key. The change time cannot be
         * set by a tool, so an in-place edit that keeps the size and restores the modification time is still detected;
         * where it is not available, such an edit made within the granularity of the modification time of the filesystem
         * is not.
         *
         * @param size the size in bytes
         * @param lastModified the modification time, with the full precision
         * @param ctime the change time, or {@code null} if the platform does not support it
         * @param fileKey the file key, e.g. the inode, or {@code null} if the platform does not support it
         */
        record Fingerprint(long size, FileTime lastModified, FileTime ctime, Object fileKey) {
        }

        FsByteLoader(Path file) {
            this.file = file;
            this.registered = fingerprint();
        }

        @Override
        public long sizeHint() {
            BasicFileAttributes attributes = attributes();
            return attributes != null ? attributes.size() : SkillLimits.UNKNOWN_SIZE;
        }

        @Override
        public byte[] load() throws IOException {
            try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                return in.readAllBytes();
            }
        }

        @Override
        public Digested digest() throws IOException {
            MessageDigest digest = sha256();
            long size = 0;
            byte[] buffer = new byte[64 * 1024];
            try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                    size += read;
                }
            }
            return new Digested(format(digest), size);
        }

        @Override
        public Object cacheKey() {
            return fingerprint();
        }

        @Override
        public Object registeredKey() {
            return registered;
        }

        private Fingerprint fingerprint() {
            BasicFileAttributes attributes = attributes();
            if (attributes == null) {
                return null;
            }
            FileTime ctime = null;
            try {
                Object value = Files.getAttribute(file, "unix:ctime", LinkOption.NOFOLLOW_LINKS);
                if (value instanceof FileTime fileTime) {
                    ctime = fileTime;
                }
            } catch (IOException | RuntimeException e) {
                // Not supported on this platform
            }
            return new Fingerprint(attributes.size(), attributes.lastModifiedTime(), ctime, attributes.fileKey());
        }

        private BasicFileAttributes attributes() {
            try {
                return Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (IOException e) {
                // The file may have been removed; the load attempt will produce a meaningful error
                return null;
            }
        }

    }

    /**
     * Loads the bytes of a programmatically registered file.
     * <p>
     * By default the bytes are loaded at most once, so that the computed digest always matches the served bytes. The
     * supplier of a dynamic file is invoked on every load and the result is not retained: its content is generated and
     * the manifest does not carry a digest.
     */
    static final class SuppliedByteLoader implements ByteLoader {

        private final Supplier<byte[]> supplier;
        private final boolean cache;
        private byte[] bytes;

        SuppliedByteLoader(Supplier<byte[]> supplier, boolean cache) {
            this.supplier = supplier;
            this.cache = cache;
        }

        @Override
        public byte[] load() {
            if (!cache) {
                return supply();
            }
            synchronized (this) {
                if (bytes == null) {
                    // The supplier may return an array that is modified later; the digest is computed from, and the
                    // clients are served, the retained copy
                    bytes = supply().clone();
                }
                return bytes;
            }
        }

        private byte[] supply() {
            return Objects.requireNonNull(supplier.get(),
                    "The content supplier of a skill file must not return null");
        }

        @Override
        public Object cacheKey() {
            return Boolean.TRUE;
        }

    }

}

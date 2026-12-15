package io.quarkiverse.mcp.server.skills.runtime;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.jboss.logging.Logger;

/**
 * Collects the files of a skill directory tree: the classpath skills root at build time, a filesystem skill directory
 * at runtime.
 * <p>
 * A skill only serves the regular files that live inside its own directory:
 * <ul>
 * <li>a symbolic link is never followed - a link such as {@code references/notes.md -> /etc/passwd} would otherwise
 * make any file readable by the application readable by any client,</li>
 * <li>a hidden file or directory is not a part of a skill - a skill directory that is a git checkout must not serve
 * its {@code .git} directory, and a stray {@code .env} file must not become a resource.</li>
 * </ul>
 */
public final class SkillFiles {

    private static final Logger LOG = Logger.getLogger(SkillFiles.class);

    private SkillFiles() {
    }

    /**
     * The files found in a skill directory tree.
     *
     * @param files the regular files found, by path relative to the walked directory; the separators are normalized
     *        so that the paths are portable
     * @param totalBytes the total size of the files, read from the file attributes
     * @param symbolicLinks the relative paths of the symbolic links that are not served
     */
    public record Scan(Map<String, Path> files, long totalBytes, List<String> symbolicLinks) {
    }

    /**
     * Walks the given directory. The content of a file is never read; its size is obtained from the file attributes.
     *
     * @throws IOException if the directory cannot be walked
     */
    public static Scan scan(Path dir) throws IOException {
        Visitor visitor = new Visitor(dir);
        Files.walkFileTree(dir, visitor);
        return new Scan(visitor.files, visitor.totalBytes, List.copyOf(visitor.symbolicLinks));
    }

    private static final class Visitor extends SimpleFileVisitor<Path> {

        private final Path dir;
        private final Map<String, Path> files = new TreeMap<>();
        private final List<String> symbolicLinks = new ArrayList<>();
        private long totalBytes;

        Visitor(Path dir) {
            this.dir = dir;
        }

        @Override
        public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attrs) {
            if (!directory.equals(dir) && isHidden(directory)) {
                LOG.debugf("Ignoring the hidden directory: %s", directory);
                return FileVisitResult.SKIP_SUBTREE;
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
            // The file tree is not walked with FOLLOW_LINKS, i.e. a symbolic link is visited as a file and the
            // attributes describe the link itself; a link to a directory is not followed either
            if (attrs.isSymbolicLink()) {
                symbolicLinks.add(relativize(file));
                return FileVisitResult.CONTINUE;
            }
            if (!attrs.isRegularFile()) {
                // Something that is neither a regular file nor a directory, such as a device or a named pipe
                LOG.debugf("Ignoring the file that is not a regular file: %s", file);
                return FileVisitResult.CONTINUE;
            }
            if (isHidden(file)) {
                LOG.debugf("Ignoring the hidden file: %s", file);
                return FileVisitResult.CONTINUE;
            }
            files.put(relativize(file), file);
            totalBytes += attrs.size();
            return FileVisitResult.CONTINUE;
        }

        private String relativize(Path file) {
            // Normalize the separators so that the paths are portable
            return dir.relativize(file).toString().replace('\\', '/');
        }

        private static boolean isHidden(Path path) {
            Path fileName = path.getFileName();
            return fileName != null && fileName.toString().startsWith(".");
        }

    }

}

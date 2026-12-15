package io.quarkiverse.mcp.server.skills.runtime.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import io.quarkiverse.mcp.server.CacheScope;
import io.smallrye.config.WithDefault;

public interface McpSkillsServerRuntimeConfig {

    /**
     * Skills config.
     */
    Skills skills();

    interface Skills {

        /**
         * Config of the skills served from the filesystem.
         */
        Fs fs();

        /**
         * If the number of skills exceeds the page size then pagination of the {@code skills/list} result is enabled and
         * the given page size is used. The pagination is disabled if set to a value less or equal to zero.
         */
        @WithDefault("50")
        int pageSize();

        /**
         * The time-to-live in milliseconds for the {@code skills/list} and {@code skills/get} results. Clients may consider
         * the result fresh for this duration. A value of {@code 0} means immediately stale.
         */
        @WithDefault("300000")
        long ttlMs();

        /**
         * The cache scope for the {@code skills/list} and {@code skills/get} results.
         */
        @WithDefault("public")
        CacheScope cacheScope();

        interface Fs {

            /**
             * The root directories of the skills served from the filesystem. Each subdirectory must be a skill, i.e.
             * contain a {@code SKILL.md} file. The directories are scanned and validated at startup.
             *
             * A root directory may be shared by multiple server configurations - a skill found in a shared root is then
             * served by all of them. However, a skill directory must not be found in multiple root directories.
             */
            Optional<List<Path>> roots();

            /**
             * If set, the root directories are rescanned periodically and the skills served are kept in sync with the
             * filesystem: a skill directory that was added is served, a directory that was removed is no longer served
             * and a skill whose set of files or {@code SKILL.md} frontmatter changed is updated. A single
             * {@code notifications/resources/list_changed} notification is sent per rescan that changed something.
             * <p>
             * The rescan covers all root directories of all server configurations; if multiple server configurations
             * set this property then the shortest interval is used. Periodic rescanning is disabled by default; the
             * {@link io.quarkiverse.mcp.server.skills.SkillManager#reloadFsSkills()} method can be used to trigger a
             * rescan at any time instead.
             */
            Optional<Duration> scanInterval();

        }

    }

}

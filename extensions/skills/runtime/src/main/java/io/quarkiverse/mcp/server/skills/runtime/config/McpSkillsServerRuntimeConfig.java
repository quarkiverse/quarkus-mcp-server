package io.quarkiverse.mcp.server.skills.runtime.config;

import java.nio.file.Path;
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
         * The root directories of the skills served from the filesystem. Each subdirectory must be a skill, i.e.
         * contain a {@code SKILL.md} file. The directories are scanned and validated at startup.
         *
         * A root directory may be shared by multiple server configurations - a skill found in a shared root is then
         * served by all of them. However, a skill directory must not be found in multiple root directories.
         */
        Optional<List<Path>> fsRoots();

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

    }

}

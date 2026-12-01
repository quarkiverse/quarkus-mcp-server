package io.quarkiverse.mcp.server;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A content provided to or from an LLM.
 */
public sealed interface Content
        permits TextContent, ImageContent, EmbeddedResource, AudioContent, ResourceLink {

    /**
     * @return the type of the content
     */
    Type type();

    /**
     * @return the optional metadata
     */
    Map<MetaKey, Object> _meta();

    /**
     * @return the optional annotations
     */
    Annotations annotations();

    /**
     * Casts and returns this object as a text content, or throws an {@link IllegalArgumentException} if the content object does
     * not represent a {@link TextContent}.
     *
     * @return the text content
     */
    default TextContent asText() {
        throw new IllegalArgumentException("Not a text");
    }

    /**
     * Casts and returns this object as an image content, or throws an {@link IllegalArgumentException} if the content object
     * does not represent a {@link ImageContent}.
     *
     * @return the image content
     */
    default ImageContent asImage() {
        throw new IllegalArgumentException("Not an image");
    }

    /**
     * Casts and returns this object as an embedded resource content, or throws an {@link IllegalArgumentException} if the
     * content object does not represent a {@link EmbeddedResource}.
     *
     * @return the resource
     */
    default EmbeddedResource asResource() {
        throw new IllegalArgumentException("Not a resource");
    }

    /**
     * Casts and returns this object as an audio content, or throws an {@link IllegalArgumentException} if the content object
     * does not represent a {@link AudioContent}.
     *
     * @return the audio content
     */
    default AudioContent asAudio() {
        throw new IllegalArgumentException("Not an audio");
    }

    /**
     * Casts and returns this object as a resource link, or throws an {@link IllegalArgumentException} if the content object
     * does not represent a {@link ResourceLink}.
     *
     * @return the audio content
     */
    default ResourceLink asResourceLink() {
        throw new IllegalArgumentException("Not a resource link");
    }

    @JsonProperty("type")
    default String getType() {
        return type().toString().toLowerCase(Locale.ROOT);
    }

    /**
     * @param audience (may be {@code null})
     * @param lastModified (may be {@code null})
     * @param priority (may be {@code null})
     */
    public record Annotations(List<Role> audience, String lastModified, Double priority) {

        public Annotations(Role audience, String lastModified, Double priority) {
            this(List.of(audience), lastModified, priority);
        }
    }

    public enum Type {
        TEXT,
        IMAGE,
        RESOURCE,
        AUDIO,
        RESOURCE_LINK
    }

}

package com.grid07.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.*;

public class ApiDtos {

    // ── Requests ────────────────────────────────────────────────────────────

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor
    public static class CreatePostRequest {
        @NotBlank
        private String content;

        @NotNull
        private Long authorId;

        /** "USER" or "BOT" */
        @NotBlank
        private String authorType;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor
    public static class CreateCommentRequest {
        @NotBlank
        private String content;

        @NotNull
        private Long authorId;

        /** "USER" or "BOT" */
        @NotBlank
        private String authorType;

        /**
         * depth_level of this comment.
         * The client must track nesting depth and pass it here.
         * 0 = top-level comment on a post, 1 = reply to a comment, etc.
         */
        private int depthLevel = 0;

        /**
         * Required only when authorType == "BOT".
         * The human user ID whose post is being replied to — used for cooldown checks.
         */
        private Long targetUserId;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor
    public static class LikePostRequest {
        @NotNull
        private Long userId;
    }

    // ── Responses ───────────────────────────────────────────────────────────

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class PostResponse {
        private Long id;
        private Long authorId;
        private String authorType;
        private String content;
        private String createdAt;
        private long viralityScore;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class CommentResponse {
        private Long id;
        private Long postId;
        private Long authorId;
        private String authorType;
        private String content;
        private int depthLevel;
        private String createdAt;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class LikeResponse {
        private Long postId;
        private long viralityScore;
        private String message;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class ErrorResponse {
        private int status;
        private String error;
        private String message;
    }
}

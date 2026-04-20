package com.grid07.controller;

import com.grid07.dto.ApiDtos.*;
import com.grid07.service.PostService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/posts")
@Slf4j
@RequiredArgsConstructor
public class PostController {

    private final PostService postService;

    // POST /api/posts
    @PostMapping
    public ResponseEntity<PostResponse> createPost(@Valid @RequestBody CreatePostRequest req) {
        log.info("[API] createPost authorId={} authorType={}", req.getAuthorId(), req.getAuthorType());
        PostResponse response = postService.createPost(req);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    // POST /api/posts/{postId}/comments
    @PostMapping("/{postId}/comments")
    public ResponseEntity<CommentResponse> addComment(
            @PathVariable Long postId,
            @Valid @RequestBody CreateCommentRequest req) {
        log.info("[API] addComment postId={} authorId={} authorType={} depth={}",
            postId, req.getAuthorId(), req.getAuthorType(), req.getDepthLevel());
        CommentResponse response = postService.addComment(postId, req);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    // POST /api/posts/{postId}/like
    @PostMapping("/{postId}/like")
    public ResponseEntity<LikeResponse> likePost(
            @PathVariable Long postId,
            @Valid @RequestBody LikePostRequest req) {
        log.info("[API] likePost postId={} userId={}", postId, req.getUserId());
        LikeResponse response = postService.likePost(postId, req);
        return ResponseEntity.ok(response);
    }
}

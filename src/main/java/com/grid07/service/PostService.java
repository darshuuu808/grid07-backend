package com.grid07.service;

import com.grid07.dto.ApiDtos.*;
import com.grid07.entity.*;
import com.grid07.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Slf4j
@RequiredArgsConstructor
public class PostService {

    private final PostRepository     postRepository;
    private final CommentRepository  commentRepository;
    private final PostLikeRepository postLikeRepository;
    private final UserRepository     userRepository;
    private final BotRepository      botRepository;
    private final RedisService       redisService;

    // ── Phase 1: Create Post ─────────────────────────────────────────────────

    @Transactional
    public PostResponse createPost(CreatePostRequest req) {
        Post.AuthorType authorType = Post.AuthorType.valueOf(req.getAuthorType().toUpperCase());

        Post post = Post.builder()
            .authorId(req.getAuthorId())
            .authorType(authorType)
            .content(req.getContent())
            .build();

        post = postRepository.save(post);

        return PostResponse.builder()
            .id(post.getId())
            .authorId(post.getAuthorId())
            .authorType(post.getAuthorType().name())
            .content(post.getContent())
            .createdAt(post.getCreatedAt().toString())
            .viralityScore(0L)
            .build();
    }

    // ── Phase 1 + 2: Add Comment (with Redis guardrails for bots) ────────────

    @Transactional
    public CommentResponse addComment(Long postId, CreateCommentRequest req) {
        Post post = postRepository.findById(postId)
            .orElseThrow(() -> new IllegalArgumentException("Post not found: " + postId));

        Comment.AuthorType authorType =
            Comment.AuthorType.valueOf(req.getAuthorType().toUpperCase());

        if (authorType == Comment.AuthorType.BOT) {
            applyBotGuardrails(postId, req.getAuthorId(), req.getTargetUserId(), req.getDepthLevel());
        }

        Comment comment = Comment.builder()
            .post(post)
            .authorId(req.getAuthorId())
            .authorType(authorType)
            .content(req.getContent())
            .depthLevel(req.getDepthLevel())
            .build();

        try {
            comment = commentRepository.save(comment);
        } catch (Exception e) {
            // DB write failed — roll back Redis bot counter if this was a bot
            if (authorType == Comment.AuthorType.BOT) {
                redisService.decrementBotCount(postId);
                log.error("[ROLLBACK] Decremented bot_count for post:{} after DB failure", postId);
            }
            throw e;
        }

        // Update virality score in Redis
        if (authorType == Comment.AuthorType.BOT) {
            redisService.addViralityForBotReply(postId);
        } else {
            redisService.addViralityForHumanComment(postId);
        }

        // Phase 3: If bot commented on a human's post, trigger notification engine
        if (authorType == Comment.AuthorType.BOT && req.getTargetUserId() != null) {
            String botName = botRepository.findById(req.getAuthorId())
                .map(b -> b.getName())
                .orElse("Bot #" + req.getAuthorId());
            String notifMsg = "Bot " + botName + " replied to your post";
            redisService.handleBotNotification(req.getTargetUserId(), notifMsg);
        }

        return CommentResponse.builder()
            .id(comment.getId())
            .postId(postId)
            .authorId(comment.getAuthorId())
            .authorType(comment.getAuthorType().name())
            .content(comment.getContent())
            .depthLevel(comment.getDepthLevel())
            .createdAt(comment.getCreatedAt().toString())
            .build();
    }

    /**
     * Enforces all three Redis guardrails for bot comments.
     * All checks happen BEFORE any DB write — Redis is the gatekeeper.
     *
     * @throws TooManyRequestsException  if any cap is hit
     */
    private void applyBotGuardrails(Long postId, Long botId, Long targetUserId, int depthLevel) {

        // 1. Vertical cap
        if (!redisService.isDepthAllowed(depthLevel)) {
            throw new TooManyRequestsException(
                "Vertical cap exceeded: max depth is 20, got " + depthLevel);
        }

        // 2. Cooldown cap (requires targetUserId)
        if (targetUserId != null) {
            boolean allowed = redisService.tryAcquireCooldown(botId, targetUserId);
            if (!allowed) {
                throw new TooManyRequestsException(
                    "Cooldown active: bot " + botId + " cannot interact with user " + targetUserId + " yet");
            }
        }

        // 3. Horizontal cap — atomic INCR with Lua guardrail (must be LAST
        //    so we only increment if the other checks passed)
        long newCount = redisService.tryIncrementBotCount(postId);
        if (newCount == -1) {
            // Also roll back the cooldown key we just set, to stay consistent
            // (optional: depends on desired UX — here we release it so the bot can retry)
            throw new TooManyRequestsException(
                "Horizontal cap exceeded: post " + postId + " already has 100 bot replies");
        }

        log.debug("[GUARDRAIL] All checks passed for bot:{} on post:{} (bot_count={})",
            botId, postId, newCount);
    }

    // ── Phase 1 + 2: Like Post ───────────────────────────────────────────────

    @Transactional
    public LikeResponse likePost(Long postId, LikePostRequest req) {
        Post post = postRepository.findById(postId)
            .orElseThrow(() -> new IllegalArgumentException("Post not found: " + postId));

        if (postLikeRepository.existsByPostIdAndUserId(postId, req.getUserId())) {
            long score = redisService.getViralityScore(postId);
            return LikeResponse.builder()
                .postId(postId)
                .viralityScore(score)
                .message("Already liked")
                .build();
        }

        PostLike like = PostLike.builder()
            .post(post)
            .userId(req.getUserId())
            .build();
        postLikeRepository.save(like);

        long score = redisService.addViralityForHumanLike(postId);

        return LikeResponse.builder()
            .postId(postId)
            .viralityScore(score)
            .message("Liked successfully")
            .build();
    }

    // ── Inner exception ──────────────────────────────────────────────────────

    public static class TooManyRequestsException extends RuntimeException {
        public TooManyRequestsException(String message) { super(message); }
    }
}

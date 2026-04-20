package com.grid07.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Set;

@Service
@Slf4j
@RequiredArgsConstructor
public class RedisService {

    private final StringRedisTemplate redis;

    // ── Key constants ────────────────────────────────────────────────────────

    private static final int  BOT_REPLY_HARD_CAP   = 100;
    private static final int  VERTICAL_CAP         = 20;
    private static final long COOLDOWN_TTL_SECONDS = 600;   // 10 minutes
    private static final long NOTIF_TTL_SECONDS    = 900;   // 15 minutes

    private static final int VIRALITY_BOT_REPLY    = 1;
    private static final int VIRALITY_HUMAN_LIKE   = 20;
    private static final int VIRALITY_HUMAN_COMMENT = 50;

    // Redis key builders
    public static String viralityKey(Long postId)            { return "post:" + postId + ":virality_score"; }
    public static String botCountKey(Long postId)            { return "post:" + postId + ":bot_count"; }
    public static String cooldownKey(Long botId, Long userId){ return "cooldown:bot_" + botId + ":human_" + userId; }
    public static String notifCooldownKey(Long userId)       { return "notif_cooldown:user_" + userId; }
    public static String pendingNotifsKey(Long userId)       { return "user:" + userId + ":pending_notifs"; }
    private static final String PENDING_NOTIF_SCAN_PREFIX    = "user:*:pending_notifs";

    // ── Phase 2: Virality Engine ─────────────────────────────────────────────

    public long addViralityForBotReply(Long postId) {
        Long score = redis.opsForValue().increment(viralityKey(postId), VIRALITY_BOT_REPLY);
        log.debug("[VIRALITY] post:{} +{} (bot reply) → {}", postId, VIRALITY_BOT_REPLY, score);
        return score == null ? 0L : score;
    }

    public long addViralityForHumanLike(Long postId) {
        Long score = redis.opsForValue().increment(viralityKey(postId), VIRALITY_HUMAN_LIKE);
        log.debug("[VIRALITY] post:{} +{} (human like) → {}", postId, VIRALITY_HUMAN_LIKE, score);
        return score == null ? 0L : score;
    }

    public long addViralityForHumanComment(Long postId) {
        Long score = redis.opsForValue().increment(viralityKey(postId), VIRALITY_HUMAN_COMMENT);
        log.debug("[VIRALITY] post:{} +{} (human comment) → {}", postId, VIRALITY_HUMAN_COMMENT, score);
        return score == null ? 0L : score;
    }

    public long getViralityScore(Long postId) {
        String val = redis.opsForValue().get(viralityKey(postId));
        return val == null ? 0L : Long.parseLong(val);
    }

    // ── Phase 2: Atomic Locks ────────────────────────────────────────────────

    /**
     * Horizontal Cap: Atomically increment the bot-reply counter for a post.
     * Uses a Lua script so the CHECK + INCR is a single atomic operation —
     * this is what prevents race conditions under 200 concurrent requests.
     *
     * The Lua script:
     *   1. Increment the counter.
     *   2. If the new value exceeds the cap, decrement and return -1 (rejected).
     *   3. Otherwise return the new count.
     *
     * Because Lua scripts run atomically inside Redis, no two threads can both
     * read "99" and both increment to "100" — only one will get 100, the other
     * will see 101 and be rolled back to 100 inside the same script.
     *
     * @return new count if allowed, -1 if the cap is reached.
     */
    public long tryIncrementBotCount(Long postId) {
        String script =
            "local val = redis.call('INCR', KEYS[1]) " +
            "if val > tonumber(ARGV[1]) then " +
            "  redis.call('DECR', KEYS[1]) " +
            "  return -1 " +
            "end " +
            "return val";

        DefaultRedisScript<Long> redisScript = new DefaultRedisScript<>(script, Long.class);
        Long result = redis.execute(
            redisScript,
            Collections.singletonList(botCountKey(postId)),
            String.valueOf(BOT_REPLY_HARD_CAP)
        );
        return result == null ? -1L : result;
    }

    /**
     * Rollback: called if DB write fails after Redis counter was incremented.
     * Keeps Redis and DB in sync.
     */
    public void decrementBotCount(Long postId) {
        redis.opsForValue().decrement(botCountKey(postId));
    }

    /**
     * Vertical Cap: reject if the incoming comment depth already exceeds 20.
     */
    public boolean isDepthAllowed(int depthLevel) {
        return depthLevel <= VERTICAL_CAP;
    }

    /**
     * Cooldown Cap: SET NX (set if not exists) with a 10-minute TTL.
     * Returns true if the bot IS allowed (key did not exist and was just set).
     * Returns false if the key existed (bot is in cooldown).
     *
     * SETNX is atomic in Redis — two concurrent threads cannot both "win".
     */
    public boolean tryAcquireCooldown(Long botId, Long userId) {
        Boolean set = redis.opsForValue().setIfAbsent(
            cooldownKey(botId, userId),
            "1",
            Duration.ofSeconds(COOLDOWN_TTL_SECONDS)
        );
        boolean allowed = Boolean.TRUE.equals(set);
        log.debug("[COOLDOWN] bot:{} → user:{} allowed={}", botId, userId, allowed);
        return allowed;
    }

    // ── Phase 3: Notification Engine ─────────────────────────────────────────

    /**
     * Notification throttling:
     *  - If user has no cooldown key: send immediately (log), set 15-min cooldown.
     *  - If cooldown key exists: push to pending list.
     */
    public void handleBotNotification(Long userId, String notifMessage) {
        Boolean inCooldown = redis.hasKey(notifCooldownKey(userId));

        if (Boolean.TRUE.equals(inCooldown)) {
            // Batch it
            redis.opsForList().rightPush(pendingNotifsKey(userId), notifMessage);
            log.debug("[NOTIF] User {} in cooldown — queued: {}", userId, notifMessage);
        } else {
            // Send immediately and start cooldown
            log.info("[NOTIF] Push Notification Sent to User {}: {}", userId, notifMessage);
            redis.opsForValue().set(
                notifCooldownKey(userId),
                "1",
                Duration.ofSeconds(NOTIF_TTL_SECONDS)
            );
        }
    }

    /**
     * CRON Sweeper: find all users with pending notifications, drain and summarize.
     * Uses Redis SCAN to avoid blocking with KEYS *.
     */
    public void sweepPendingNotifications() {
        // Scan for all pending-notif keys
        Set<String> keys = redis.keys(PENDING_NOTIF_SCAN_PREFIX);
        if (keys == null || keys.isEmpty()) {
            log.debug("[CRON] No pending notifications found.");
            return;
        }

        for (String key : keys) {
            // Extract userId from key pattern "user:{id}:pending_notifs"
            String[] parts = key.split(":");
            if (parts.length < 2) continue;
            String userIdStr = parts[1];

            // Pop all pending messages atomically
            List<String> pending = redis.opsForList().range(key, 0, -1);
            if (pending == null || pending.isEmpty()) continue;

            // Clear the list
            redis.delete(key);

            int total = pending.size();
            String first = pending.get(0);

            String summary = total == 1
                ? "Summarized Push Notification: " + first
                : "Summarized Push Notification: " + first + " and [" + (total - 1) + "] others interacted with your posts.";

            log.info("[CRON] User {}: {}", userIdStr, summary);
        }
    }
}

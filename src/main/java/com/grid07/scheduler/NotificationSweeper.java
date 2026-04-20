package com.grid07.scheduler;

import com.grid07.service.RedisService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Slf4j
@RequiredArgsConstructor
public class NotificationSweeper {

    private final RedisService redisService;

    /**
     * Runs every 5 minutes.
     * In production this simulates the 15-minute sweep window.
     *
     * Scans all pending notification lists, drains them, and logs a summary.
     * No in-memory state — all counters and lists live in Redis.
     */
    @Scheduled(fixedRate = 5 * 60 * 1000)   // 5 minutes in ms
    public void sweepNotifications() {
        log.info("[CRON] Starting notification sweep...");
        redisService.sweepPendingNotifications();
        log.info("[CRON] Notification sweep complete.");
    }
}

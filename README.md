# Grid07 – Backend Engineering Assignment
**Spring Boot Microservice: Core API & Guardrails**

---

## Quick Start

```bash
# 1. Start Postgres + Redis
docker-compose up -d

# 2. Build and run
./mvnw spring-boot:run
```

App starts on `http://localhost:8080`

---

## Project Structure

```
src/main/java/com/grid07/
├── config/         RedisConfig.java
├── controller/     PostController, SeedController, GlobalExceptionHandler
├── dto/            ApiDtos.java (all request/response models)
├── entity/         User, Bot, Post, Comment, PostLike
├── repository/     JPA repos for each entity
├── scheduler/      NotificationSweeper.java (CRON @Scheduled)
└── service/
    ├── RedisService.java   ← all Redis operations (guardrails, virality, notifications)
    └── PostService.java    ← orchestration: Redis check → DB write
```

---

## Phase-by-Phase Approach

### Phase 1 – Core API & Database
- JPA entities with PostgreSQL as the source of truth for all content.
- `POST /api/posts` → creates a post (USER or BOT author).
- `POST /api/posts/{id}/comments` → adds a comment, with Redis guardrails enforced first for bot authors.
- `POST /api/posts/{id}/like` → idempotent like (duplicate likes are silently ignored, not re-scored).

### Phase 2 – Virality Engine
Virality scores are stored in Redis keys (`post:{id}:virality_score`) and updated atomically with `INCR`:
- Bot reply → +1
- Human like → +20
- Human comment → +50

### Phase 3 – Notification Engine
When a bot interacts with a user's post:
- **No cooldown key** → log "Push Notification Sent", set a 15-min TTL key.
- **Cooldown key exists** → push message to `user:{id}:pending_notifs` (Redis List).

A `@Scheduled` task runs every 5 minutes, scans for all pending lists, drains them, and logs a summarized message per user.

---

## Thread Safety – How the Atomic Locks Work

This section directly addresses the race condition test (200 concurrent bot requests on a single post).

### The Problem
A naïve implementation would:
1. Read the current bot count from Redis (`GET post:{id}:bot_count`)
2. Check if `count < 100`
3. If yes, increment (`INCR post:{id}:bot_count`) and proceed

Under concurrent load, two threads can both read `99`, both pass the check, and both increment to `100` and `101`. The cap breaks.

### The Solution: Lua Script (Atomic INCR + Guard)

The horizontal cap uses a **Lua script executed inside Redis**:

```lua
local val = redis.call('INCR', KEYS[1])
if val > tonumber(ARGV[1]) then
  redis.call('DECR', KEYS[1])
  return -1
end
return val
```

**Why this is thread-safe:**
Redis executes Lua scripts atomically — the entire script runs as a single indivisible operation. No other client can interleave a command between the `INCR` and the guard check. This means:
- Thread A and Thread B both arrive when count = 99.
- Redis processes them one at a time (single-threaded command execution).
- Thread A's script: INCR → 100, `100 > 100` is false → return 100. ✅
- Thread B's script: INCR → 101, `101 > 100` is true → DECR back to 100 → return -1. ❌ (rejected with 429)

The database is never written to until Redis returns a valid count. **Redis is the gatekeeper; PostgreSQL only sees approved writes.**

### Cooldown Cap (SETNX)
`setIfAbsent` in Spring Data Redis maps to Redis `SET NX PX` — a single atomic command. Two concurrent threads cannot both "win" the same key creation. One gets `true`, the other gets `false`.

### Vertical Cap
A simple integer comparison before any Redis or DB call. No concurrency concern.

### Statelessness
No `HashMap`, `static` variables, or application-level state. Every counter, cooldown, and pending notification lives exclusively in Redis. The Spring Boot app is fully stateless and can be horizontally scaled.

### DB Rollback on Failure
If the DB write fails after the Redis bot counter was incremented, `PostService` calls `redisService.decrementBotCount(postId)` in the catch block to keep Redis and the database in sync.

---

## API Reference

| Method | Endpoint | Description |
|--------|----------|-------------|
| POST | `/api/posts` | Create a post |
| POST | `/api/posts/{id}/comments` | Add a comment (bot guardrails applied) |
| POST | `/api/posts/{id}/like` | Like a post |
| POST | `/api/seed/user` | Create a test user |
| POST | `/api/seed/bot` | Create a test bot |

### Bot Comment Request Body
```json
{
  "content": "Bot reply text",
  "authorId": 1,
  "authorType": "BOT",
  "depthLevel": 0,
  "targetUserId": 1
}
```
`targetUserId` is required for cooldown checks when `authorType` is `BOT`.

### Error Responses
| Status | Trigger |
|--------|---------|
| 400 | Missing/invalid request fields |
| 404 | Post not found |
| 429 | Horizontal cap (>100 bot replies), vertical cap (depth >20), or cooldown active |
| 500 | Unexpected server error |

---

## Tech Stack
- Java 17, Spring Boot 3.2
- PostgreSQL 16 (source of truth)
- Redis 7 (guardrails, virality scores, notifications — all state)
- Docker Compose (local infra)

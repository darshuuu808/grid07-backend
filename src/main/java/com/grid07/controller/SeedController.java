package com.grid07.controller;

import com.grid07.entity.Bot;
import com.grid07.entity.User;
import com.grid07.repository.BotRepository;
import com.grid07.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Utility controller for quickly seeding test data.
 * Not part of the core spec but saves time during manual + Postman testing.
 */
@RestController
@RequestMapping("/api/seed")
@RequiredArgsConstructor
public class SeedController {

    private final UserRepository userRepository;
    private final BotRepository  botRepository;

    @PostMapping("/user")
    public ResponseEntity<User> createUser(@RequestBody Map<String, Object> body) {
        User user = User.builder()
            .username((String) body.get("username"))
            .isPremium(Boolean.parseBoolean(String.valueOf(body.getOrDefault("isPremium", false))))
            .build();
        return ResponseEntity.ok(userRepository.save(user));
    }

    @PostMapping("/bot")
    public ResponseEntity<Bot> createBot(@RequestBody Map<String, Object> body) {
        Bot bot = Bot.builder()
            .name((String) body.get("name"))
            .personaDescription((String) body.getOrDefault("personaDescription", ""))
            .build();
        return ResponseEntity.ok(botRepository.save(bot));
    }
}

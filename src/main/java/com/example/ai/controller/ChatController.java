package com.example.ai.controller;

import com.example.ai.service.AiAssistantService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

@RestController
@RequestMapping("/api/assistant")
public class ChatController {

    private final AiAssistantService aiAssistantService;

    public ChatController(AiAssistantService aiAssistantService) {
        this.aiAssistantService = aiAssistantService;
    }


    @PostMapping("/ask")
    public CompletableFuture<Map<String, Object>> ask(@RequestBody Map<String, String> body) {
        String userId = body.get("userId");
        String question = body.get("question");

        return aiAssistantService.answer(userId, question)
                .thenApply(answer -> Map.of(
                        "userId", userId,
                        "question", question,
                        "answer", answer,
                        "timestamp", System.currentTimeMillis()
                ));
    }
}

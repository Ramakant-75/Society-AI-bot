package com.example.ai.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.Map;

@Service
public class OllamaClient {

    private final WebClient webClient;
    private final String model;

    public OllamaClient(
            @Value("${ollama.host}") String host,
            @Value("${ollama.port}") int port,
            @Value("${ollama.model}") String model
    ) {
        this.webClient = WebClient.builder()
                .baseUrl("http://" + host + ":" + port)
                .build();
        this.model = model;
    }

    public String generate(String prompt) {
        Map<String, Object> body = Map.of(
                "model", model,
                "prompt", prompt,
                "stream", false
        );

        return webClient.post()
                .uri("/api/generate")
                .bodyValue(body)
                .retrieve()
                .bodyToMono(Map.class)
                .map(resp -> (String) resp.get("response"))
                .block();
    }
}

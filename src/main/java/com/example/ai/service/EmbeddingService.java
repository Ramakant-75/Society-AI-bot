package com.example.ai.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;
import java.util.Map;

@Service
public class EmbeddingService {

    private final WebClient webClient;
    private final String embeddingModel;

    public EmbeddingService(
            @Value("${ollama.host}") String host,
            @Value("${ollama.port}") int port,
            @Value("${ollama.embedding-model:nomic-embed-text}") String embeddingModel
    ) {
        this.webClient = WebClient.builder()
                .baseUrl("http://" + host + ":" + port)
                .build();
        this.embeddingModel = embeddingModel;
    }

    @SuppressWarnings("unchecked")
    public float[] getEmbedding(String text) {
        Map<String, Object> body = Map.of(
                "model", embeddingModel,
                "prompt", text
        );

        Map<String, Object> response = webClient.post()
                .uri("/api/embeddings")
                .bodyValue(body)
                .retrieve()
                .bodyToMono(Map.class)
                .block();

        if (response == null || !response.containsKey("embedding")) {
            throw new RuntimeException("Failed to generate embedding for text: " + text);
        }

        List<Double> embeddingList = (List<Double>) response.get("embedding");
        float[] embedding = new float[embeddingList.size()];
        for (int i = 0; i < embeddingList.size(); i++) {
            embedding[i] = embeddingList.get(i).floatValue();
        }
        return embedding;
    }
}

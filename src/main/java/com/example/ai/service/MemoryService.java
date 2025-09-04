package com.example.ai.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.*;

@Service
@Slf4j
public class MemoryService {

    private final WebClient webClient;
    private final int retentionDays;
    private final int maxMessagesPerUser;

    public MemoryService(
            @Value("${qdrant.host}") String host,
            @Value("${qdrant.port}") int port,
            @Value("${memory.retention-days}") int retentionDays,
            @Value("${memory.max-messages-per-user}") int maxMessagesPerUser
    ) {
        this.webClient = WebClient.builder()
                .baseUrl("http://" + host + ":" + port)
                .build();
        this.retentionDays = retentionDays;
        this.maxMessagesPerUser = maxMessagesPerUser;

        try {
            initializeCollectionAndIndex();
        } catch (Exception e) {
            log.error("Failed to initialize Qdrant collection or index: {}", e.getMessage(), e);
            throw new RuntimeException("Qdrant initialization failed", e);
        }
    }

    void initializeCollectionAndIndex() {
        // Check if collection exists and has correct configuration
        try {
            Map<String, Object> response = webClient.get()
                    .uri("/collections/conversation_memory")
                    .retrieve()
                    .bodyToMono(Map.class)
                    .block();
            log.info("Collection info: {}", response);

            // Check vector size
            Map<String, Object> result = (Map<String, Object>) response.get("result");
            Map<String, Object> config = (Map<String, Object>) result.get("config");
            Map<String, Object> params = (Map<String, Object>) config.get("params");
            Map<String, Object> vectors = (Map<String, Object>) params.get("vectors");
            Integer vectorSize = (Integer) vectors.get("size");

            if (!vectorSize.equals(768)) {
                log.warn("Collection exists with incorrect vector size: {}. Deleting and recreating.", vectorSize);
                deleteCollection();
                createCollection();
            }
        } catch (Exception e) {
            log.info("Collection does not exist or error occurred: {}. Creating new collection.", e.getMessage());
            createCollection();
        }

        // Create payload index
        createPayloadIndex();
    }

    private void deleteCollection() {
        try {
            String response = webClient.delete()
                    .uri("/collections/conversation_memory")
                    .retrieve()
                    .bodyToMono(String.class)
                    .block();
            log.info("Collection deleted: {}", response);
        } catch (Exception e) {
            log.warn("Failed to delete collection: {}", e.getMessage());
        }
    }

    private void createCollection() {
        Map<String, Object> body = Map.of(
                "vectors", Map.of(
                        "size", 768,  // Match nomic-embed-text
                        "distance", "Cosine"
                )
        );

        try {
            String response = webClient.put()
                    .uri("/collections/conversation_memory")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .onStatus(status -> status.isError(), clientResponse -> {
                        return clientResponse.bodyToMono(String.class)
                                .map(errorBody -> {
                                    log.error("Failed to create collection: Status {}, Body: {}", clientResponse.statusCode(), errorBody);
                                    return new RuntimeException("Collection creation failed: " + errorBody);
                                });
                    })
                    .bodyToMono(String.class)
                    .block();
            log.info("Collection creation response: {}", response);
        } catch (Exception e) {
            log.error("Error creating collection: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to create Qdrant collection", e);
        }
    }

    public void createPayloadIndex() {
        Map<String, Object> body = Map.of(
                "field_name", "timestamp",
                "field_schema", "integer"
        );

        try {
            String response = webClient.put()
                    .uri("/collections/conversation_memory/index")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .onStatus(status -> status.isError(), clientResponse -> {
                        return clientResponse.bodyToMono(String.class)
                                .map(errorBody -> {
                                    log.error("Failed to create payload index: Status {}, Body: {}", clientResponse.statusCode(), errorBody);
                                    return new RuntimeException("Payload index creation failed: " + errorBody);
                                });
                    })
                    .bodyToMono(String.class)
                    .block();
            log.info("Payload index creation response: {}", response);
        } catch (Exception e) {
            log.error("Error creating payload index: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to create Qdrant payload index", e);
        }
    }

    public void storeMemory(String userId, String text, float[] embedding) {
        Map<String, Object> point = Map.of(
                "id", UUID.randomUUID().toString(),
                "vector", embedding,
                "payload", Map.of(
                        "userId", userId,
                        "text", text,
                        "timestamp", System.currentTimeMillis()
                )
        );

        webClient.put()
                .uri("/collections/conversation_memory/points?wait=true")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("points", List.of(point)))
                .retrieve()
                .bodyToMono(String.class)
                .block();

        // Cleanup after storing
        cleanupOldMemories(userId);
        enforceLimit(userId);
    }

    @SuppressWarnings("unchecked")
    public List<String> searchMemory(float[] embedding, int limit) {
        Map<String, Object> body = Map.of(
                "vector", embedding,
                "limit", limit,
                "with_payload", true,
                "with_vector", false
        );

        log.info("Searching memory with vector length: {}", embedding.length);
        log.info("Search body: {}", body);

        try {
            Map<String, Object> response = webClient.post()
                    .uri("/collections/conversation_memory/points/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .onStatus(status -> status.isError(), clientResponse -> {
                        return clientResponse.bodyToMono(String.class)
                                .map(errorBody -> {
                                    log.error("Qdrant search error: Status {}, Body: {}", clientResponse.statusCode(), errorBody);
                                    return new RuntimeException("Qdrant search failed: " + errorBody);
                                });
                    })
                    .bodyToMono(Map.class)
                    .block();

            log.info("Qdrant search response: {}", response);

            if (response == null || !response.containsKey("result")) {
                log.warn("No results in Qdrant response: {}", response);
                return List.of();
            }

            Object resultObj = response.get("result");
            if (!(resultObj instanceof List)) {
                log.error("Unexpected result type in Qdrant response: {}. Expected List, got {}", resultObj.getClass().getName(), resultObj);
                return List.of();
            }

            List<Map<String, Object>> results = (List<Map<String, Object>>) resultObj;
            List<String> memories = new ArrayList<>();
            for (Map<String, Object> result : results) {
                Map<String, Object> payload = (Map<String, Object>) result.get("payload");
                if (payload != null && payload.containsKey("text")) {
                    memories.add((String) payload.get("text"));
                }
            }
            log.info("Retrieved memories: {}", memories);
            return memories;
        } catch (Exception e) {
            log.error("Search memory failed: {}", e.getMessage(), e);
            return List.of();
        }
    }

    /** Deletes memories older than retentionDays */
    public void cleanupOldMemories(String userId) {
        long cutoff = System.currentTimeMillis() - (retentionDays * 24L * 60 * 60 * 1000);

        Map<String, Object> filter = Map.of(
                "must", List.of(
                        Map.of("key", "userId", "match", Map.of("value", userId)),
                        Map.of("key", "timestamp", "range", Map.of("lt", cutoff))
                )
        );

        Map<String, Object> body = Map.of("filter", filter);

        webClient.post()
                .uri("/collections/conversation_memory/points/delete")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .retrieve()
                .bodyToMono(String.class)
                .block();
    }

    /** Keeps only maxMessagesPerUser */
    @SuppressWarnings("unchecked")
    public void enforceLimit(String userId) {
        Map<String, Object> filter = Map.of(
                "must", List.of(
                        Map.of("key", "userId", "match", Map.of("value", userId))
                )
        );

        Map<String, Object> body = Map.of(
                "filter", filter,
                "limit", maxMessagesPerUser,
                "with_payload", true,
                "with_vector", false,
                "order_by", Map.of(
                        "key", "timestamp",
                        "order", "desc"
                )
        );

        try {
            Map<String, Object> response = webClient.post()
                    .uri("/collections/conversation_memory/points/scroll")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .onStatus(status -> status.isError(), clientResponse -> {
                        return clientResponse.bodyToMono(String.class)
                                .map(errorBody -> {
                                    log.error("Qdrant scroll error: Status {}, Body: {}", clientResponse.statusCode(), errorBody);
                                    return new RuntimeException("Qdrant scroll failed: " + errorBody);
                                });
                    })
                    .bodyToMono(Map.class)
                    .block();

            log.info("Qdrant scroll response: {}", response);

            if (response == null || !response.containsKey("result")) {
                log.warn("No results in Qdrant scroll response: {}", response);
                return;
            }

            Map<String, Object> result = (Map<String, Object>) response.get("result");
            if (!result.containsKey("points")) {
                log.warn("No points in Qdrant scroll result: {}", result);
                return;
            }

            List<Map<String, Object>> points = (List<Map<String, Object>>) result.get("points");
            if (points.size() > maxMessagesPerUser) {
                List<Object> idsToDelete = new ArrayList<>();
                for (int i = maxMessagesPerUser; i < points.size(); i++) {
                    idsToDelete.add(points.get(i).get("id"));
                }

                if (!idsToDelete.isEmpty()) {
                    webClient.post()
                            .uri("/collections/conversation_memory/points/delete")
                            .contentType(MediaType.APPLICATION_JSON)
                            .bodyValue(Map.of("points", idsToDelete))
                            .retrieve()
                            .bodyToMono(String.class)
                            .block();
                    log.info("Deleted excess points: {}", idsToDelete);
                }
            }
        } catch (Exception e) {
            log.error("Failed to enforce limit: {}", e.getMessage(), e);
            throw e;
        }
    }

//    public void createPayloadIndex() {
//        Map<String, Object> body = Map.of(
//                "field_name", "timestamp",
//                "field_schema", Map.of(
//                        "type", "integer",  // Since timestamp is a long (numeric)
//                        "range", true       // Enable range index
//                )
//        );
//
//        webClient.put()
//                .uri("/collections/conversation_memory/index")
//                .contentType(MediaType.APPLICATION_JSON)
//                .bodyValue(body)
//                .retrieve()
//                .bodyToMono(String.class)
//                .block();
//    }
}

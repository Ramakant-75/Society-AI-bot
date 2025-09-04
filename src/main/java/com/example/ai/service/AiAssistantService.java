package com.example.ai.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

@Slf4j
@Service
public class AiAssistantService {

    private final QueryService queryService;
    private final JdbcTemplate jdbcTemplate;
    private final SQLValidator sqlValidator;
    private final MemoryService memoryService;
    private final EmbeddingService embeddingService;

    public AiAssistantService(QueryService queryService,
                              JdbcTemplate jdbcTemplate,
                              SQLValidator sqlValidator,
                              MemoryService memoryService,
                              EmbeddingService embeddingService) {
        this.queryService = queryService;
        this.jdbcTemplate = jdbcTemplate;
        this.sqlValidator = sqlValidator;
        this.memoryService = memoryService;
        this.embeddingService = embeddingService;

        memoryService.initializeCollectionAndIndex();
    }

    /**
     * Asynchronous answer generation.
     */
    @Async
    public CompletableFuture<String> answer(String userId, String userQuestion) {
        try {
            // Step 1: Embed new question
            float[] embedding = embeddingService.getEmbedding(userQuestion);

            // Step 2: Retrieve last context from Qdrant
            List<String> pastContext = memoryService.searchMemory(embedding, 5);

            String schema = """
Database schema (MySQL):

Table: donation
- id (bigint, PK)
- amount (double)
- date (date)
- payment_mode (enum: CASH, CHEQUE, UPI)
- remarks (varchar)
- room_number (varchar)
- building (varchar)
- is_external (boolean)
- name (varchar)

Table: expense
- id (bigint, PK)
- added_by (varchar)
- amount (double)
- category (varchar)
- date (date)
- description (varchar)

Table: expense_payment
- id (bigint, PK)
- amount (double)
- note (varchar)
- paid_by (varchar)
- payment_date (date)
- payment_method (varchar)
- expense_id (FK → expense.id)

Table: expense_attachment
- id (bigint, PK)
- content_type (varchar)
- file (mediumblob)
- file_name (varchar)
- expense_id (FK → expense.id)

Table: users
- id (bigint, PK)
- username (varchar, unique)
- password (varchar)
- role (enum: ADMIN, USER)
- is_active (varchar)
""";


            // Step 3: Construct augmented prompt with history
            String augmentedPrompt = """
                    You are an AI financial assistant for festival management.
                    User can ask about donations and expenses.
                    You must generate a safe SELECT SQL query based on the conversation context and current question.
                    Use the provided context to inform your response, but prioritize the current question.
                    
                    Database schema (MySQL):
                    %s
                    
                    Conversation so far:
                    %s
                    
                    Current question:
                    %s
                    """.formatted(schema,String.join("\n", pastContext), userQuestion);
            log.info("Augmented prompt sent to Ollama: {}", augmentedPrompt);

            // Step 4: Generate SQL
            String sql = queryService.generateSql(augmentedPrompt);

            if (!sqlValidator.isSafe(sql)) {
                return CompletableFuture.completedFuture("⚠️ Unsafe SQL detected. AI generated: " + sql);
            }

            // Step 5: Execute SQL and format answer
            List<Map<String, Object>> result = jdbcTemplate.queryForList(sql);
            String formattedAnswer = formatResult(result);

            // Step 6: Save conversation step into Qdrant
            memoryService.storeMemory(
                    userId,
                    "Q: " + userQuestion + " | SQL: " + sql + " | A: " + formattedAnswer,
                    embedding
            );

            return CompletableFuture.completedFuture(formattedAnswer);

        } catch (Exception e) {
            return CompletableFuture.completedFuture("❌ Error executing query. Error: " + e.getMessage());
        }
    }

    /** Formats DB results into readable text */
    private String formatResult(List<Map<String, Object>> result) {
        if (result == null || result.isEmpty()) {
            return "{\"message\": \"No data found.\"}";
        }

        if (result.size() == 1 && result.get(0).size() == 1) {
            Object value = result.get(0).values().iterator().next();
            return "{\"value\": \"" + (value != null ? value.toString() : "No data available") + "\"}";
        }

        List<Map<String, String>> formattedResult = result.stream().map(row -> {
            Map<String, String> formattedRow = new HashMap<>();
            row.forEach((key, value) -> formattedRow.put(key, value != null ? value.toString() : "NULL"));
            return formattedRow;
        }).collect(Collectors.toList());

        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(formattedResult);
        } catch (Exception e) {
            log.error("Failed to serialize result: {}", e.getMessage(), e);
            return "{\"error\": \"Failed to format result\"}";
        }
    }
}

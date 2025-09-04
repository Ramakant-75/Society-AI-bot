package com.example.ai.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.Map;

@Slf4j
@Service
public class QueryService {

    private final WebClient webClient;
    private final String model;

    public QueryService(
            @Value("${ollama.host}") String host,
            @Value("${ollama.port}") int port,
            @Value("${ollama.model}") String model
    ) {
        this.webClient = WebClient.builder()
                .baseUrl("http://" + host + ":" + port)
                .build();
        this.model = model;
    }

    public String generateSql(String question) {
        String prompt = """
        You are an expert SQL generator for MySQL.
        Answer ONLY with valid SQL inside a JSON object.
        
        Rules:
        - Only query the following tables: donation, expense, expense_payment, expense_attachment, users.
        - Only SELECT queries are allowed.
        - Use aggregates (SUM, MAX, AVG, COUNT) when relevant.
        - For questions about highest/lowest values, use GROUP BY, ORDER BY, and LIMIT as needed.
        - For questions about a specific year (e.g., "2025"), use the YEAR(date) function
        - Never use DELETE, INSERT, UPDATE, DROP.
        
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
        
        Example output format:
        {
          "sql": "SELECT SUM(amount) FROM donation WHERE YEAR(date) = 2025;"
        }
        
        User question:
        %s
        """.formatted(question);

        try {
            Map<String, Object> response = webClient.post()
                    .uri("/api/generate")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of(
                            "model", model,
                            "prompt", prompt,
                            "format", "json", // Enforce JSON response
                            "stream", false
                    ))
                    .retrieve()
                    .bodyToMono(Map.class)
                    .block();

            if (response == null || !response.containsKey("response")) {
                throw new RuntimeException("Empty response from Ollama");
            }

            // Parse out SQL from JSON string
            String jsonResponse = response.get("response").toString().trim();
            log.info("Ollama raw response: {}", jsonResponse);

            // Convert to Map
            Map<String, Object> parsed = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readValue(jsonResponse, Map.class);

            return parsed.getOrDefault("sql", "").toString();

        } catch (Exception e) {
            throw new RuntimeException("Failed to generate SQL: " + e.getMessage(), e);
        }
    }
}

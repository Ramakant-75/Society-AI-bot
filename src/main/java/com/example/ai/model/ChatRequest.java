package com.example.ai.model;

import jakarta.validation.constraints.NotBlank;


public record ChatRequest(
        @NotBlank String userId,
        @NotBlank String question
) {}

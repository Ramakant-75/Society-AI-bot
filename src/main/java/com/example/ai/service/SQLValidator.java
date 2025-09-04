package com.example.ai.service;

import org.springframework.stereotype.Component;

@Component
public class SQLValidator {

    public boolean isSafe(String sql) {
        if (sql == null) return false;

        String normalized = sql.trim().toUpperCase();

        // Only allow SELECT queries
        if (!normalized.startsWith("SELECT")) {
            return false;
        }

        // Block dangerous keywords
        String[] blacklist = {"DROP", "DELETE", "UPDATE", "INSERT", "ALTER", "TRUNCATE"};
        for (String word : blacklist) {
            if (normalized.contains(word)) {
                return false;
            }
        }

        return true;
    }
}

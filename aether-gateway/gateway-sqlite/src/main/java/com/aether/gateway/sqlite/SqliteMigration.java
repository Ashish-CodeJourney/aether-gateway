package com.aether.gateway.sqlite;

public record SqliteMigration(int version, String sql) {
    public SqliteMigration {
        if (version < 1) {
            throw new IllegalArgumentException("migration versions start at 1");
        }
    }
}

package com.aether.gateway.sqlite;

public class SqliteException extends RuntimeException {
    public SqliteException(String message, Throwable cause) {
        super(message, cause);
    }
}

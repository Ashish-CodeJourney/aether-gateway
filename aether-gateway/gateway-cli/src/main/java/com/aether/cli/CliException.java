package com.aether.cli;

public final class CliException extends RuntimeException {

    public static final int DOMAIN_FAILURE = 1;
    public static final int USAGE = 2;
    public static final int TEMPORARY_FAILURE = 75;
    public static final int NO_PERMISSION = 77;
    public static final int CONFIG_ERROR = 78;

    private final String code;
    private final String fix;
    private final int exitCode;

    public CliException(String code, String message, String fix, int exitCode) {
        super(message);
        this.code = code;
        this.fix = fix;
        this.exitCode = exitCode;
    }

    public String code() {
        return code;
    }

    public String fix() {
        return fix;
    }

    public int exitCode() {
        return exitCode;
    }

    public boolean isTransient() {
        return exitCode == TEMPORARY_FAILURE;
    }
}

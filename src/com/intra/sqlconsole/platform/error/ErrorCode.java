package com.intra.sqlconsole.platform.error;

public enum ErrorCode {
    VALIDATION_ERROR(400, "VALIDATION_ERROR"),
    UNAUTHORIZED(401, "UNAUTHORIZED"),
    FORBIDDEN(403, "FORBIDDEN"),
    NOT_FOUND(404, "NOT_FOUND"),
    CONFLICT(409, "CONFLICT"),
    PAYLOAD_TOO_LARGE(413, "PAYLOAD_TOO_LARGE"),
    LOGIN_LOCKED(429, "LOGIN_LOCKED"),
    WHERE_REQUIRED(422, "WHERE_REQUIRED"),
    TAUTOLOGY_WHERE(422, "TAUTOLOGY_WHERE"),
    ROW_LIMIT_EXCEEDED(422, "ROW_LIMIT_EXCEEDED"),
    UNSUPPORTED_SQL(422, "UNSUPPORTED_SQL"),
    TOO_MANY_STATEMENTS(422, "TOO_MANY_STATEMENTS"),
    SQL_EXEC_FAILED(422, "SQL_EXEC_FAILED"),
    DB_ERROR(500, "DB_ERROR"),
    INTERNAL(500, "INTERNAL_ERROR");

    private final int status;
    private final String name;

    ErrorCode(int status, String name) {
        this.status = status;
        this.name = name;
    }

    public int status() {
        return status;
    }

    public String code() {
        return name;
    }
}

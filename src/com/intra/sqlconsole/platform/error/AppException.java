package com.intra.sqlconsole.platform.error;

/** 业务异常：携带稳定的错误码与 HTTP 状态，由全局处理器统一转为 JSON。 */
public class AppException extends RuntimeException {

    private final ErrorCode code;

    public AppException(ErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    public AppException(ErrorCode code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }

    public static AppException validation(String message) {
        return new AppException(ErrorCode.VALIDATION_ERROR, message);
    }
}

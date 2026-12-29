package org.contractcompare.common;

public class AppException extends RuntimeException {
    public final int status;
    public final String code;

    public AppException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static AppException notFound() {
        return new AppException(404, "NOT_FOUND", "记录不存在或无权访问");
    }
}

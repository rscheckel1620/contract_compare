package org.contractcompare.common;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

@RestControllerAdvice
public class Errors {
    private static final Logger LOG = LoggerFactory.getLogger(Errors.class);

    @ExceptionHandler(AppException.class)
    ResponseEntity<?> app(AppException e) {
        return response(e.status, e.code, e.getMessage());
    }

    @ExceptionHandler({
        IllegalArgumentException.class,
        MethodArgumentNotValidException.class,
        org.springframework.http.converter.HttpMessageNotReadableException.class,
        org.springframework.web.bind.MissingRequestHeaderException.class,
        org.springframework.web.multipart.support.MissingServletRequestPartException.class
    })
    ResponseEntity<?> invalid(Exception e) {
        return response(400, "INVALID_REQUEST", "请检查输入内容、必填项和请求格式");
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<?> size(Exception e) {
        return response(413, "FILE_TOO_LARGE", "单个文件不能超过 50 MiB");
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<?> unknown(Exception e) {
        String id = RequestAudit.requestId();
        LOG.error("request={} exception={}", id, e.getClass().getSimpleName());
        if (e instanceof software.amazon.awssdk.services.s3.model.S3Exception s3)
            LOG.error(
                    "request={} storageStatus={} storageCode={}",
                    id,
                    s3.statusCode(),
                    s3.awsErrorDetails() == null ? "unknown" : s3.awsErrorDetails().errorCode());
        return ResponseEntity.status(500)
                .body(
                        Map.of(
                                "code",
                                "INTERNAL_ERROR",
                                "message",
                                "处理失败，请稍后重试",
                                "requestId",
                                id,
                                "retryable",
                                false));
    }

    private ResponseEntity<?> response(int status, String code, String message) {
        var builder = ResponseEntity.status(status);
        if (status == 429) builder.header("Retry-After", "60");
        return builder.body(
                Map.of(
                        "code",
                        code,
                        "message",
                        message,
                        "requestId",
                        RequestAudit.requestId(),
                        "retryable",
                        status == 429 || status == 503));
    }
}

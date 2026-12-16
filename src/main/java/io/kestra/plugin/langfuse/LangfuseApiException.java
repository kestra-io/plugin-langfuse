package io.kestra.plugin.langfuse;

import lombok.Getter;

@Getter
public class LangfuseApiException extends RuntimeException {
    private final int status;

    public LangfuseApiException(String message, int status) {
        super(message);
        this.status = status;
    }

    public LangfuseApiException(String message, Throwable cause) {
        super(message, cause);
        this.status = -1;
    }
}

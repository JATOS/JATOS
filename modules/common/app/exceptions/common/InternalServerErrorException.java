package exceptions.common;

import general.common.ApiEnvelope.ErrorCode;

import java.io.Serial;

import static play.mvc.Http.Status.INTERNAL_SERVER_ERROR;

/**
 * Reports a server-side failure as HTTP 500. The error handler hides the message from clients
 * but preserves the error code.
 */
public class InternalServerErrorException extends HttpException {

    @Serial
    private static final long serialVersionUID = 1L;

    public InternalServerErrorException(String message) {
        this(message, ErrorCode.UNEXPECTED_ERROR);
    }

    public InternalServerErrorException(String message, ErrorCode errorCode) {
        super(INTERNAL_SERVER_ERROR, message, errorCode);
    }

}

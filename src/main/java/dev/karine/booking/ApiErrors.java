package dev.karine.booking;

import java.net.URI;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiErrors {
    @ExceptionHandler(DomainException.class)
    ProblemDetail domain(DomainException error) {
        return problem(error.status(), error.code(), error.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalid(MethodArgumentNotValidException error) {
        ProblemDetail result = problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid reservation fields.");
        List<String> fields = error.getBindingResult().getFieldErrors().stream()
                .map(field -> field.getField()).distinct().sorted().toList();
        result.setProperty("fields", fields);
        return result;
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ProblemDetail missingHeader(MissingRequestHeaderException error) {
        return problem(HttpStatus.BAD_REQUEST, "MISSING_HEADER", "Required Idempotency-Key header is missing.");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail malformed(HttpMessageNotReadableException error) {
        return problem(HttpStatus.BAD_REQUEST, "MALFORMED_JSON", "Expected a valid JSON reservation body with known fields.");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail invalidIdentifier(MethodArgumentTypeMismatchException error) {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_IDENTIFIER", "Reservation identifier must be a UUID.");
    }

    private ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail result = ProblemDetail.forStatusAndDetail(status, detail);
        result.setTitle(status.getReasonPhrase());
        result.setType(URI.create("urn:booking-ledger:problem:" + code.toLowerCase(java.util.Locale.ROOT).replace('_', '-')));
        result.setProperty("code", code);
        return result;
    }
}

package dev.scalepath;

import jakarta.validation.ConstraintViolationException;
import org.springframework.http.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import java.io.IOException;
import java.util.Map;

@RestControllerAdvice
public class ApiErrors {
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<?> invalid(IllegalArgumentException ex) { return error(400, ex.getMessage()); }
    @ExceptionHandler({MethodArgumentNotValidException.class, ConstraintViolationException.class, HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<?> validation(Exception ex) { return error(400, "Check the repository and workload fields. Users: 1–100M; requests/day: 1–10,000; peak multiplier: 1–100; latency: 10–60,000 ms."); }
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<?> tooLarge() { return error(413, "Upload a source ZIP of at most 10 MB."); }
    @ExceptionHandler(IOException.class)
    ResponseEntity<?> input(IOException ex) { return error(400, "Could not read the source archive. Check ZIP format, source-only size limits, and GitHub availability."); }
    @ExceptionHandler(InterruptedException.class)
    ResponseEntity<?> interrupted() { Thread.currentThread().interrupt(); return error(503, "Repository download was interrupted. Try again."); }
    @ExceptionHandler(AnalysisController.BusyException.class)
    ResponseEntity<?> busy() { return error(429, "Two analyses are already running. Try again shortly."); }
    private ResponseEntity<?> error(int status, String message) { return ResponseEntity.status(status).body(Map.of("error", message)); }
}

package dev.throttlekit.limiter.error;

import java.io.IOException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

import com.fasterxml.jackson.databind.ObjectMapper;

/** Writes an {@link ErrorBody} from places that run before Spring MVC, such as servlet filters. */
public final class ErrorResponses {

    private ErrorResponses() {}

    public static void write(HttpServletRequest request, HttpServletResponse response, ObjectMapper json,
                             HttpStatus status, String code, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        json.writeValue(response.getOutputStream(), new ErrorBody(code, message, RequestIds.of(request)));
    }
}

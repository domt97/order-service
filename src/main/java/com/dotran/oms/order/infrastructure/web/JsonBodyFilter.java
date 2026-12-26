package com.dotran.oms.order.infrastructure.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * A request whose content type is not JSON → 415, on every path and before anything reads the body (after the request id,
 * before oms-core's request log and security). A form or multipart body would become request parameters, and that log prints
 * them: a delivery address sent with the wrong content type would be in it (BR-ORD-15). Without a content type nothing
 * becomes a parameter, so a call without a body ({@code accept}) passes; a handler that needs a body refuses it itself.
 * The answer is written here: {@code sendError} would run the error page with the request.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class JsonBodyFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String contentType = request.getContentType();
        if (contentType == null || isJson(contentType)) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        // Chosen by the client: only path characters survive, so it is safe inside a JSON string.
        String path = request.getRequestURI().replaceAll("[^A-Za-z0-9/_.~-]", "?");
        response.getWriter().write("{\"timestamp\":\"" + Instant.now() + "\",\"status\":415,"
                + "\"error\":\"Content-Type must be application/json\",\"path\":\"" + path
                + "\",\"code\":\"UNSUPPORTED_MEDIA_TYPE\"}");
    }

    private static boolean isJson(String contentType) {
        try {
            return MediaType.APPLICATION_JSON.equalsTypeAndSubtype(MediaType.parseMediaType(contentType));
        } catch (InvalidMediaTypeException e) {
            return false;
        }
    }
}

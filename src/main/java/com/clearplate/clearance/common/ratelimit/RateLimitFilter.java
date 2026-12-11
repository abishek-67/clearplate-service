package com.clearplate.clearance.common.ratelimit;

import com.clearplate.clearance.common.exception.GlobalExceptionHandler;
import com.clearplate.clearance.common.security.AuthenticatedUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@EnableConfigurationProperties(RateLimitProperties.class)
public class RateLimitFilter extends OncePerRequestFilter {

    private final RateLimitProperties properties;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final DefaultRedisScript<List> rateLimitScript;

    public RateLimitFilter(
            RateLimitProperties properties,
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.rateLimitScript = new DefaultRedisScript<>();
        this.rateLimitScript.setLocation(new ClassPathResource("scripts/rate_limit.lua"));
        this.rateLimitScript.setResultType(List.class);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (!properties.enabled()) {
            filterChain.doFilter(request, response);
            return;
        }

        RuleMatch rule = matchRule(request);
        if (rule == null) {
            filterChain.doFilter(request, response);
            return;
        }

        @SuppressWarnings("unchecked")
        List<Long> result = (List<Long>) redisTemplate.execute(
                rateLimitScript,
                List.of(rule.redisKey()),
                String.valueOf(rule.limit()),
                String.valueOf(rule.windowSeconds())
        );

        if (result != null && result.size() >= 2 && result.get(0) == 0L) {
            long retryAfter = Math.max(1L, result.get(1));
            writeTooManyRequests(request, response, retryAfter);
            return;
        }

        filterChain.doFilter(request, response);
    }

    private RuleMatch matchRule(HttpServletRequest request) {
        String path = request.getRequestURI();
        String method = request.getMethod();

        if (HttpMethod.POST.matches(method) && "/api/v1/orders".equals(path)) {
            String subject = resolveUserOrIpSubject(request);
            return new RuleMatch(
                    "rate:orders:" + subject,
                    properties.ordersLimit(),
                    properties.ordersWindowSeconds()
            );
        }

        if (path != null && path.startsWith("/api/v1/auth/")) {
            return new RuleMatch(
                    "rate:auth:ip:" + resolveClientIp(request),
                    properties.authLimit(),
                    properties.authWindowSeconds()
            );
        }

        return null;
    }

    private static String resolveUserOrIpSubject(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AuthenticatedUser user) {
            return "user:" + user.id();
        }
        return "ip:" + resolveClientIp(request);
    }

    private static String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    private void writeTooManyRequests(
            HttpServletRequest request,
            HttpServletResponse response,
            long retryAfterSeconds
    ) throws IOException {
        ProblemDetail problem = GlobalExceptionHandler.createProblemDetail(
                HttpStatus.TOO_MANY_REQUESTS,
                "Too Many Requests",
                "Rate limit exceeded. Please retry after " + retryAfterSeconds + " seconds.",
                "RATE_LIMIT_EXCEEDED"
        );
        problem.setInstance(URI.create(request.getRequestURI()));

        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), problem);
    }

    private record RuleMatch(String redisKey, long limit, long windowSeconds) {
    }
}

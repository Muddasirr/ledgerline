package io.github.muddasirr.ledgerline.ratelimit;

import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import io.github.muddasirr.ledgerline.LedgerProperties;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Per-client token bucket in Redis, shared across replicas. The whole read-refill-take step is
 * one Lua script, so it's atomic, and it uses Redis's clock, so app servers' clocks don't matter.
 */
@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    private final StringRedisTemplate redis;
    private final LedgerProperties.RateLimit limits;
    private final DefaultRedisScript<List> script;

    public RateLimitInterceptor(StringRedisTemplate redis, LedgerProperties props) {
        this.redis = redis;
        this.limits = props.rateLimit();
        this.script = new DefaultRedisScript<>();
        this.script.setLocation(new ClassPathResource("scripts/token_bucket.lua"));
        this.script.setResultType(List.class);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!limits.enabled() || auth == null || !auth.isAuthenticated()) {
            return true;
        }
        List<?> result = redis.execute(script, List.of("ratelimit:" + auth.getName()),
                Integer.toString(limits.capacity()), Double.toString(limits.refillPerSecond()), "1");
        boolean allowed = ((Number) result.get(0)).intValue() == 1;
        response.setHeader("RateLimit-Limit", Integer.toString(limits.capacity()));
        response.setHeader("RateLimit-Remaining", result.get(1).toString());
        if (allowed) {
            return true;
        }
        long retryMs = ((Number) result.get(2)).longValue();
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", Long.toString(Math.max(1, (retryMs + 999) / 1000)));
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write("{\"title\":\"Too Many Requests\",\"status\":429,\"code\":\"RATE_LIMITED\"}");
        return false;
    }
}

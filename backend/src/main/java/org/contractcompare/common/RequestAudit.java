package org.contractcompare.common;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
@ConditionalOnProperty(name = "app.role", havingValue = "api", matchIfMissing = true)
public class RequestAudit extends OncePerRequestFilter {
    private record Context(String id, String ip) {}

    private static final ThreadLocal<Context> CURRENT = new ThreadLocal<>();

    public static String requestId() {
        var c = CURRENT.get();
        return c == null ? UUID.randomUUID().toString() : c.id();
    }

    public static String sourceIp() {
        var c = CURRENT.get();
        return c == null ? null : c.ip();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest q, HttpServletResponse s, FilterChain chain)
            throws ServletException, IOException {
        String id = UUID.randomUUID().toString();
        String ip = q.getHeader("X-Forwarded-For");
        if (ip == null) ip = q.getRemoteAddr();
        if (ip.length() > 64) ip = ip.substring(0, 64);
        CURRENT.set(new Context(id, ip));
        s.setHeader("X-Request-ID", id);
        try {
            chain.doFilter(q, s);
        } finally {
            CURRENT.remove();
        }
    }
}

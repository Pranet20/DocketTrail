package in.demo.filing.organisation;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
class TraceFilter extends OncePerRequestFilter {
    static final ThreadLocal<UUID> current = new ThreadLocal<>();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        UUID trace = UUID.randomUUID();
        current.set(trace);
        response.setHeader("X-Docket-Trace",trace.toString());
        try {
            chain.doFilter(request,response);
        } finally {
            current.remove();
        }
    }
}

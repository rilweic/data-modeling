package com.datamodeling.iam.api;

import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.iam.service.AuthService;
import com.datamodeling.iam.service.AuthService.UserInfo;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

@Component
public class AuthFilter extends OncePerRequestFilter {

    private final AuthService authService;

    public AuthFilter(AuthService authService) {
        this.authService = authService;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (!path.startsWith("/api/v1/")) {
            return true;
        }
        return path.equals("/api/v1/auth/login") || "OPTIONS".equalsIgnoreCase(request.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String token = AuthController.extractBearerToken(request);
        Optional<UserInfo> userOpt = authService.resolveToken(token);
        if (userOpt.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"error\":\"Unauthorized\",\"message\":\"请先登录\"}");
            return;
        }

        UserInfo user = userOpt.get();
        String wsParam = request.getParameter("workspaceId");
        if (wsParam != null && !wsParam.isBlank()) {
            long wsId;
            try {
                wsId = Long.parseLong(wsParam.trim());
            } catch (NumberFormatException ex) {
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.getWriter().write("{\"error\":\"Bad Request\",\"message\":\"无效的 workspaceId 参数\"}");
                return;
            }
            if (wsId != RoleGuard.DEFAULT_WORKSPACE_ID) {
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.getWriter().write("{\"error\":\"Forbidden\",\"message\":\"当前 V1 单工作空间模式仅允许访问默认工作空间\"}");
                return;
            }
        }
        request.setAttribute(RequestContext.ATTR_TENANT_ID, user.tenantId());
        request.setAttribute(RequestContext.ATTR_ACTOR_ID, user.username());
        request.setAttribute(RequestContext.ATTR_ROLE_CODE, user.roleCode());
        filterChain.doFilter(request, response);
    }
}

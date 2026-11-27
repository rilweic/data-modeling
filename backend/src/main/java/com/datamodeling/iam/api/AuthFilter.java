package com.datamodeling.iam.api;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.iam.service.AuthService;
import com.datamodeling.iam.service.AuthService.UserInfo;
import com.datamodeling.iam.service.WorkspaceService;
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
    private final WorkspaceService workspaceService;

    public AuthFilter(AuthService authService, WorkspaceService workspaceService) {
        this.authService = authService;
        this.workspaceService = workspaceService;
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
            writeJsonError(response, HttpServletResponse.SC_UNAUTHORIZED, "Unauthorized", "请先登录");
            return;
        }

        UserInfo user = userOpt.get();
        String wsParam = request.getParameter("workspaceId");
        String wsHeader = request.getHeader("X-Workspace-Id");

        Long parsedParam = null;
        Long parsedHeader = null;
        try {
            if (wsParam != null && !wsParam.isBlank()) {
                parsedParam = Long.parseLong(wsParam.trim());
            }
            if (wsHeader != null && !wsHeader.isBlank()) {
                parsedHeader = Long.parseLong(wsHeader.trim());
            }
        } catch (NumberFormatException ex) {
            writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "Bad Request", "无效的 workspaceId 参数");
            return;
        }
        if (parsedParam != null && parsedHeader != null && !parsedParam.equals(parsedHeader)) {
            writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "Bad Request",
                    "请求参数 workspaceId 与请求头 X-Workspace-Id 不一致");
            return;
        }

        long resolvedWorkspaceId = parsedParam != null ? parsedParam
                : (parsedHeader != null ? parsedHeader : RoleGuard.DEFAULT_WORKSPACE_ID);

        String path = request.getRequestURI();
        boolean isWorkspaceBootstrapEndpoint = path.equals("/api/v1/auth/me")
                || path.equals("/api/v1/auth/logout")
                || path.equals("/api/v1/iam/workspaces");

        String effectiveRole = user.roleCode();
        if (isWorkspaceBootstrapEndpoint) {
            // Try resolving workspace role if member; fallback cleanly so user can always query their accessible workspaces or logout
            try {
                effectiveRole = workspaceService.resolveEffectiveRole(
                        user.tenantId(), user.username(), user.roleCode(), resolvedWorkspaceId);
            } catch (DomainException ignored) {
                var accessible = workspaceService.listAccessibleWorkspaces(
                        user.tenantId(), user.username(), user.roleCode());
                if (!accessible.isEmpty()) {
                    resolvedWorkspaceId = accessible.get(0).id();
                    effectiveRole = accessible.get(0).effectiveRoleCode();
                } else {
                    effectiveRole = RoleGuard.VIEWER;
                }
            }
        } else {
            try {
                effectiveRole = workspaceService.resolveEffectiveRole(
                        user.tenantId(), user.username(), user.roleCode(), resolvedWorkspaceId);
            } catch (DomainException ex) {
                writeJsonError(response, ex.getStatus().value(), ex.getStatus().getReasonPhrase(), ex.getMessage());
                return;
            }
        }

        request.setAttribute(RequestContext.ATTR_TENANT_ID, user.tenantId());
        request.setAttribute(RequestContext.ATTR_WORKSPACE_ID, resolvedWorkspaceId);
        request.setAttribute(RequestContext.ATTR_ACTOR_ID, user.username());
        request.setAttribute(RequestContext.ATTR_ROLE_CODE, effectiveRole);
        filterChain.doFilter(request, response);
    }

    private void writeJsonError(HttpServletResponse response, int status, String error, String message) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        String safeMsg = message == null ? "" : message.replace("\"", "'");
        response.getWriter().write("{\"error\":\"" + error + "\",\"message\":\"" + safeMsg + "\"}");
    }
}

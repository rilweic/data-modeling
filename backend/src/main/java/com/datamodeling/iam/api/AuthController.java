package com.datamodeling.iam.api;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.iam.service.AuthService;
import com.datamodeling.iam.service.AuthService.LoginResult;
import com.datamodeling.iam.service.AuthService.UserInfo;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    public record LoginReq(@NotBlank String username, @NotBlank String password) {}

    @PostMapping("/login")
    public LoginResult login(@Valid @RequestBody LoginReq body) {
        return authService.login(body.username(), body.password());
    }

    @GetMapping("/me")
    public UserInfo me(HttpServletRequest request) {
        String token = extractBearerToken(request);
        UserInfo base = authService.resolveToken(token)
                .orElseThrow(() -> new DomainException(HttpStatus.UNAUTHORIZED, "未登录或会话已过期"));
        Object effectiveRole = request.getAttribute(RequestContext.ATTR_ROLE_CODE);
        if (effectiveRole instanceof String role && !role.isBlank()) {
            return new UserInfo(base.id(), base.tenantId(), base.username(), base.displayName(), role);
        }
        return base;
    }

    @PostMapping("/logout")
    public void logout(HttpServletRequest request) {
        authService.logout(extractBearerToken(request));
    }

    public static String extractBearerToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            return header.substring(7).trim();
        }
        return null;
    }
}

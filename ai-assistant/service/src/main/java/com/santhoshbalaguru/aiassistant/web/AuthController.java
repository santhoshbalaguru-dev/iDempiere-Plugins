package com.santhoshbalaguru.aiassistant.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.santhoshbalaguru.aiassistant.idempiere.IdempiereClient;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.santhoshbalaguru.aiassistant.idempiere.IdempiereAuthException;
import com.santhoshbalaguru.aiassistant.security.LoginRateLimiter;

/** Standalone login for Phase 1. The iDempiere plugin replaces this in Phase 6. */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final IdempiereClient idempiere;
    private final LoginRateLimiter limiter;

    public AuthController(IdempiereClient idempiere, LoginRateLimiter limiter) {
        this.idempiere = idempiere;
        this.limiter = limiter;
    }

    public record LoginRequest(@NotBlank String userName, @NotBlank String password,
                               @NotNull Integer clientId, @NotNull Integer roleId,
                               @NotNull Integer organizationId, Integer warehouseId,
                               String language) {}

    public record LoginResponse(String token) {}

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest req, HttpServletRequest http) {
        String ipKey = "ip:" + http.getRemoteAddr();
        String userKey = "user:" + req.userName().trim().toLowerCase();
        if (limiter.isBlocked(ipKey) || limiter.isBlocked(userKey)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Too many failed logins. Try again later.");
        }
        try {
            String pre = idempiere.login(req.userName(), req.password());
            String language = req.language() == null || req.language().isBlank() ? "en_US" : req.language();
            String scoped = idempiere.selectContext(pre, req.clientId(), req.roleId(),
                    req.organizationId(), req.warehouseId(), language);
            limiter.reset(userKey); // only the user key: a valid login must not clear the address counter
            return new LoginResponse(scoped);
        } catch (IdempiereAuthException e) {
            limiter.recordFailure(ipKey);
            limiter.recordFailure(userKey);
            throw e;
        }
    }
}

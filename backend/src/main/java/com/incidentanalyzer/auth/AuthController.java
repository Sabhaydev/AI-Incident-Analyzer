package com.incidentanalyzer.auth;

import com.incidentanalyzer.audit.AuditService;
import com.incidentanalyzer.common.AppProperties;
import com.incidentanalyzer.common.NotFoundException;
import com.incidentanalyzer.common.RateLimiter;
import com.incidentanalyzer.users.User;
import com.incidentanalyzer.users.UserController.UserDto;
import com.incidentanalyzer.users.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    public record LoginRequest(@NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 128) String password) {}

    public record LoginResponse(String accessToken, String tokenType, Instant expiresAt, UserDto user) {}

    /** Pre-computed hash used to keep login timing constant when the email is unknown. */
    private final String dummyHash;

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final JwtEncoder jwtEncoder;
    private final AppProperties props;
    private final AuditService audit;
    private final RateLimiter rateLimiter;

    public AuthController(UserRepository users, PasswordEncoder passwordEncoder, JwtEncoder jwtEncoder,
                          AppProperties props, AuditService audit, RateLimiter rateLimiter) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.jwtEncoder = jwtEncoder;
        this.props = props;
        this.audit = audit;
        this.rateLimiter = rateLimiter;
        this.dummyHash = passwordEncoder.encode(java.util.UUID.randomUUID().toString());
    }

    @PostMapping("/login")
    @Transactional
    public LoginResponse login(@Valid @RequestBody LoginRequest req, HttpServletRequest http) {
        rateLimiter.check("login", http.getRemoteAddr(), props.rateLimit().loginPerMinute());
        User user = users.findByEmailIgnoreCase(req.email().trim()).orElse(null);
        String hash = user != null && user.getPasswordHash() != null ? user.getPasswordHash() : dummyHash;
        boolean matches = passwordEncoder.matches(req.password(), hash);
        if (user == null || !matches || !user.isActive()) {
            audit.recordAnonymous("LOGIN_FAILED", req.email().trim().toLowerCase(), http.getRemoteAddr());
            throw new BadCredentialsException("Invalid credentials");
        }
        user.markLogin();
        Instant now = Instant.now();
        Instant expiresAt = now.plus(props.security().accessTokenTtl());
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("incident-analyzer")
                .subject(user.getId().toString())
                .issuedAt(now)
                .expiresAt(expiresAt)
                .claim("email", user.getEmail())
                .claim("name", user.getDisplayName())
                .claim("roles", List.of(user.getRole().name()))
                .build();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
        audit.recordFor(user, "LOGIN_SUCCEEDED", "User", user.getId().toString(), Map.of(), http.getRemoteAddr());
        return new LoginResponse(token, "Bearer", expiresAt, UserDto.from(user));
    }

    @GetMapping("/me")
    public UserDto me() {
        return users.findById(CurrentUser.id()).map(UserDto::from)
                .orElseThrow(() -> new NotFoundException("User", CurrentUser.id()));
    }
}

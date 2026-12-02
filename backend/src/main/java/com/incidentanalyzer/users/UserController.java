package com.incidentanalyzer.users;

import com.incidentanalyzer.audit.AuditService;
import com.incidentanalyzer.auth.CurrentUser;
import com.incidentanalyzer.common.BadRequestException;
import com.incidentanalyzer.common.ConflictException;
import com.incidentanalyzer.common.NotFoundException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/users")
public class UserController {

    public record UserDto(UUID id, String email, String displayName, User.Role role, User.Status status,
                          Instant createdAt, Instant lastLoginAt) {
        public static UserDto from(User u) {
            return new UserDto(u.getId(), u.getEmail(), u.getDisplayName(), u.getRole(), u.getStatus(),
                    u.getCreatedAt(), u.getLastLoginAt());
        }
    }

    public record CreateUserRequest(@NotBlank @Email @Size(max = 254) String email,
                                    @NotBlank @Size(max = 120) String displayName,
                                    @NotBlank @Size(min = 10, max = 128) String password,
                                    @NotNull User.Role role) {}

    public record UpdateUserRequest(User.Role role, User.Status status) {}

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final AuditService audit;

    public UserController(UserRepository users, PasswordEncoder passwordEncoder, AuditService audit) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.audit = audit;
    }

    /** Lightweight directory used for incident assignment; available to every signed-in user. */
    @GetMapping("/directory")
    public List<Map<String, Object>> directory() {
        return users.findAllByOrderByCreatedAtAsc().stream()
                .filter(User::isActive)
                .filter(u -> u.getRole() != User.Role.VIEWER)
                .map(u -> Map.<String, Object>of("id", u.getId(), "displayName", u.getDisplayName(), "email", u.getEmail()))
                .toList();
    }

    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public List<UserDto> list() {
        return users.findAllByOrderByCreatedAtAsc().stream().map(UserDto::from).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public UserDto create(@Valid @RequestBody CreateUserRequest req) {
        if (users.existsByEmailIgnoreCase(req.email())) {
            throw new ConflictException("A user with this email already exists");
        }
        User user = users.save(new User(req.email(), req.displayName(), passwordEncoder.encode(req.password()), req.role()));
        audit.record("USER_CREATED", "User", user.getId().toString(), Map.of("email", user.getEmail(), "role", user.getRole()));
        return UserDto.from(user);
    }

    @PatchMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public UserDto update(@PathVariable UUID id, @RequestBody UpdateUserRequest req) {
        User user = users.findById(id).orElseThrow(() -> new NotFoundException("User", id));
        if (user.getId().equals(CurrentUser.id())) {
            throw new BadRequestException("You cannot change your own role or status");
        }
        if (req.role() != null) user.setRole(req.role());
        if (req.status() != null) user.setStatus(req.status());
        audit.record("USER_UPDATED", "User", id.toString(),
                Map.of("role", user.getRole(), "status", user.getStatus()));
        return UserDto.from(user);
    }
}

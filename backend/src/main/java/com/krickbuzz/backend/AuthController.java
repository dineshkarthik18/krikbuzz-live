package com.krickbuzz.backend;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
class AuthController {
    private final AuthService auth;

    private final RequestLimits limits;

    AuthController(AuthService auth, RequestLimits limits) {
        this.limits = limits;
        this.auth = auth;
    }

    // Public input has no role or authority field.
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Signup(@NotBlank @Email @Size(max = 254) String email,
                  @NotBlank @Size(min = 8, max = 256) String password,
                  @NotBlank @Size(max = 100) String name) {
        Signup {
            if (email != null) email = email.strip();
            if (name != null) name = name.strip();
        }

        @Override public String toString() { return "Signup[redacted]"; }
    }

    record Login(@NotBlank @Email @Size(max = 254) String email,
                 @NotBlank @Size(max = 256) String password) {
        Login {
            if (email != null) email = email.strip();
        }

        @Override public String toString() { return "Login[redacted]"; }
    }

    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    AuthService.Result signup(@Valid @RequestBody Signup request) {
        return auth.signup(request.email(), request.password(), request.name());
    }

    @PostMapping("/login")
    AuthService.Result login(@Valid @RequestBody Login request, HttpServletResponse response) {
        limits.checkLogin(request.email(), response);
        return auth.login(request.email(), request.password());
    }

    // Validation exceptions may contain rejected passwords. Do not serialize or log them.
    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    void badInput() {}
}

package com.krickbuzz.backend;

import jakarta.validation.Validator;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "krickbuzz.admin.enabled", havingValue = "true")
class AdminBootstrap implements ApplicationRunner {
    private final AuthService auth;
    private final Environment environment;
    private final Validator validator;

    AdminBootstrap(AuthService auth, Environment environment, Validator validator) {
        this.auth = auth;
        this.environment = environment;
        this.validator = validator;
    }

    @Override
    public void run(ApplicationArguments args) {
        var input = new AuthController.Signup(environment.getProperty("krickbuzz.admin.email"),
                environment.getProperty("krickbuzz.admin.password"), "Local administrator");
        if (!validator.validate(input).isEmpty()) {
            throw new IllegalStateException("Admin bootstrap requires a valid KRICKBUZZ_ADMIN_EMAIL "
                    + "and KRICKBUZZ_ADMIN_PASSWORD (8-256 characters)");
        }
        auth.bootstrapAdmin(input.email(), input.password());
    }
}

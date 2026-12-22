package com.tomato.admin.bootstrap;

import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import com.tomato.user.repository.UserRepository;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class AdminBootstrapService {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapService.class);

    private final AdminBootstrapProperties properties;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public AdminBootstrapService(
            AdminBootstrapProperties properties,
            UserRepository userRepository,
            PasswordEncoder passwordEncoder
    ) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public void bootstrapAdminIfConfigured() {
        if (!StringUtils.hasText(properties.email()) || !StringUtils.hasText(properties.password())) {
            log.info("Skipping admin bootstrap: ADMIN_EMAIL or ADMIN_PASSWORD not configured");
            return;
        }

        String normalizedEmail = properties.email().trim().toLowerCase(Locale.ROOT);
        Optional<User> existingUser = userRepository.findByEmailIgnoreCase(normalizedEmail);
        if (existingUser.isPresent()) {
            User user = existingUser.get();
            if (user.getRole() != Role.ADMIN) {
                throw new IllegalStateException(
                        "Cannot bootstrap ADMIN: configured ADMIN_EMAIL belongs to non-ADMIN account"
                );
            }
            log.debug("Admin account already exists for configured ADMIN_EMAIL");
            return;
        }

        String adminName = StringUtils.hasText(properties.name())
                ? properties.name().trim()
                : "Tomato System Admin";
        String passwordHash = passwordEncoder.encode(properties.password());
        User adminUser = new User(adminName, normalizedEmail, passwordHash, Role.ADMIN, null);
        userRepository.save(adminUser);
        log.info("Bootstrapped initial ADMIN account");
    }
}

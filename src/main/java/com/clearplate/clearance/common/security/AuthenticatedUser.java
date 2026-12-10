package com.clearplate.clearance.common.security;

import com.clearplate.clearance.auth.Role;
import java.util.UUID;

public record AuthenticatedUser(
        UUID id,
        String email,
        Role role
) {
}

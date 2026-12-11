package com.clearplate.clearance.order.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record RedeemOrderRequest(
        @NotBlank(message = "Pickup OTP is required")
        @Pattern(regexp = "^\\d{6}$", message = "Pickup OTP must be a 6-digit code")
        String pickupOtp
) {
}

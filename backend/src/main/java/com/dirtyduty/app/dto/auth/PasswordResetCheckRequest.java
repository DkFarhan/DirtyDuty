package com.dirtyduty.app.dto.auth;

/** The reset link's token, checked without being used up. */
public record PasswordResetCheckRequest(String token) {}

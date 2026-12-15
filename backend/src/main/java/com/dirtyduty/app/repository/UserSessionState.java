package com.dirtyduty.app.repository;

import java.time.OffsetDateTime;

/**
 * The user-row fields checked on every authenticated API request: whether the session's credentials
 * version is still current, and whether the email is verified.
 */
public record UserSessionState(long credentialsVersion, OffsetDateTime emailVerifiedAt) {}

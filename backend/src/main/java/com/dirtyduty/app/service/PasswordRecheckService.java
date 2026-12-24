package com.dirtyduty.app.service;

import com.dirtyduty.app.exception.LoginTemporarilyThrottledException;
import com.dirtyduty.app.security.SecurityEvents;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Asks someone signed in for their password again, counting wrong ones towards the same limits as
 * signing in. Call it outside a transaction: it hashes, which shouldn't hold row locks or a pooled
 * connection. The caller then checks under its lock that the hash is still the one checked here.
 */
@Service
public class PasswordRecheckService {
  private final PasswordLoginProtectionService loginProtection;
  private final PasswordEncoder passwordEncoder;

  public PasswordRecheckService(
      PasswordLoginProtectionService loginProtection, PasswordEncoder passwordEncoder) {
    this.loginProtection = loginProtection;
    this.passwordEncoder = passwordEncoder;
  }

  /**
   * Whether the password is right.
   *
   * @throws LoginTemporarilyThrottledException after too many wrong ones (429)
   */
  public boolean matches(String email, String sourceIp, String password, String passwordHash) {
    if (password == null || passwordHash == null) return false;
    try {
      return loginProtection.attempt(
          email,
          sourceIp,
          () -> {
            if (!passwordEncoder.matches(password, passwordHash)) {
              throw new BadCredentialsException("Wrong password");
            }
            return true;
          });
    } catch (BadCredentialsException exception) {
      SecurityEvents.authenticationFailed();
      return false;
    } catch (LoginTemporarilyThrottledException exception) {
      throw new LoginTemporarilyThrottledException(
          "Too many password attempts. Please wait and try again.");
    }
  }
}

package com.dirtyduty.app.security;

import com.dirtyduty.app.exception.InvalidCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Hashes and checks passwords through the {@link PasswordHashingGate}. */
public class BoundedPasswordEncoder implements PasswordEncoder {
  private final PasswordEncoder delegate;
  private final PasswordHashingGate gate;

  public BoundedPasswordEncoder(PasswordEncoder delegate, PasswordHashingGate gate) {
    this.delegate = delegate;
    this.gate = gate;
  }

  @Override
  public String encode(CharSequence rawPassword) {
    if (!isText(rawPassword)) {
      throw new InvalidCredentialsException("Choose a different password.");
    }
    return gate.run(() -> delegate.encode(rawPassword));
  }

  @Override
  public boolean matches(CharSequence rawPassword, String encodedPassword) {
    // Nobody's password: none can be saved.
    if (!isText(rawPassword)) return false;
    return gate.run(() -> delegate.matches(rawPassword, encodedPassword));
  }

  /** Half an emoji (a lone surrogate) has no bytes to hash. */
  private static boolean isText(CharSequence value) {
    return value == null
        || value.codePoints().noneMatch(point -> Character.getType(point) == Character.SURROGATE);
  }

  @Override
  public boolean upgradeEncoding(String encodedPassword) {
    return delegate.upgradeEncoding(encodedPassword);
  }
}

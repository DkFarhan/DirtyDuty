package com.dirtyduty.app.security;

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
    return gate.run(() -> delegate.encode(rawPassword));
  }

  @Override
  public boolean matches(CharSequence rawPassword, String encodedPassword) {
    return gate.run(() -> delegate.matches(rawPassword, encodedPassword));
  }

  @Override
  public boolean upgradeEncoding(String encodedPassword) {
    return delegate.upgradeEncoding(encodedPassword);
  }
}

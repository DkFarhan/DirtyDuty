package com.dirtyduty.app.security;

import java.util.Collection;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.User;

/**
 * The principal {@link CustomUserDetailsService} returns: the user row's credentials version read
 * together with the password hash that sign-in checks, so a session is stamped with the version
 * that matched the password it was signed in with. Never stored in a session: {@link
 * SessionCredentials#signIn} saves a plain {@link User} in its place.
 */
public class CredentialsVersionedUser extends User {
  private static final long serialVersionUID = 1L;

  private final long credentialsVersion;

  public CredentialsVersionedUser(
      String username,
      String password,
      boolean enabled,
      boolean accountNonLocked,
      Collection<? extends GrantedAuthority> authorities,
      long credentialsVersion) {
    super(username, password, enabled, true, true, accountNonLocked, authorities);
    this.credentialsVersion = credentialsVersion;
  }

  public long getCredentialsVersion() {
    return credentialsVersion;
  }
}

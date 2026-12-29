package com.dirtyduty.app.repository;

import com.dirtyduty.app.entity.User;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, UUID> {

  // lower() on both sides, like the unique index on the email. Spring Data's own IgnoreCase query
  // says upper(), which no index serves, and every signed-in request makes this read.
  @Query("select user from User user where lower(user.email) = lower(:email)")
  Optional<User> findByEmailIgnoreCase(@Param("email") String email);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select user from User user where lower(user.email) = lower(:email)")
  Optional<User> findByEmailIgnoreCaseForUpdate(@Param("email") String email);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select user from User user where user.id = :id")
  Optional<User> findByIdForUpdate(@Param("id") UUID id);

  @Query("select count(user) > 0 from User user where lower(user.email) = lower(:email)")
  boolean existsByEmailIgnoreCase(@Param("email") String email);

  /**
   * Call in the transaction that sets or clears the password: signs out every session. Atomic, so
   * it only ever goes up, whatever a concurrent save of a stale User entity writes.
   */
  @Modifying
  @Query(
      value = "UPDATE users SET credentials_version = credentials_version + 1 WHERE id = :id",
      nativeQuery = true)
  int bumpCredentialsVersion(@Param("id") UUID id);

  /** What every authenticated API request checks, in one read: see {@link UserSessionState}. */
  @Query(
      "select new com.dirtyduty.app.repository.UserSessionState("
          + "user.credentialsVersion, user.emailVerifiedAt) "
          + "from User user where lower(user.email) = lower(:email)")
  Optional<UserSessionState> findSessionStateByEmail(@Param("email") String email);
}

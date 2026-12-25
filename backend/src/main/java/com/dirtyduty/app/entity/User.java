package com.dirtyduty.app.entity;

import com.dirtyduty.app.entity.enums.AccountStatus;
import jakarta.persistence.*;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.DynamicUpdate;

/**
 * {@code @DynamicUpdate}: a save writes only the columns it changed. Without it, a save from a read
 * taken before a password change (e.g. a display-name update) would write the old password hash
 * back and the old password would work again.
 */
@Entity
@DynamicUpdate
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
public class User {

  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  @Column(name = "id", nullable = false, updatable = false)
  private UUID id;

  @Column(name = "email", nullable = false, length = 320)
  private String email;

  @Column(name = "password_hash", length = 255)
  private String passwordHash;

  @Column(name = "display_name", nullable = false, length = 100)
  private String displayName;

  @Column(name = "avatar_url")
  private String avatarUrl;

  @Column(name = "timezone", nullable = false, length = 100)
  private String timezone = "UTC";

  @Enumerated(EnumType.STRING)
  @Column(name = "account_status", nullable = false, length = 20)
  private AccountStatus accountStatus = AccountStatus.ACTIVE;

  @Column(name = "email_verified_at")
  private OffsetDateTime emailVerifiedAt;

  @Column(name = "terms_accepted_version", length = 32)
  private String termsAcceptedVersion;

  @Column(name = "privacy_policy_accepted_version", length = 32)
  private String privacyPolicyAcceptedVersion;

  @Column(name = "legal_accepted_at")
  private OffsetDateTime legalAcceptedAt;

  /** When they passed the 13+ check. What they answered is never kept. */
  @Column(name = "age_confirmed_at")
  private OffsetDateTime ageConfirmedAt;

  /** When they were refused by it: the account is locked, then deleted 30 days later. */
  @Column(name = "age_refused_at")
  private OffsetDateTime ageRefusedAt;

  @Column(name = "display_name_personalization_completed", nullable = false)
  private boolean displayNamePersonalizationCompleted = true;

  /**
   * Goes up by one whenever the password is set or cleared for an existing account, in the same
   * transaction ({@code UserRepository.bumpCredentialsVersion}). Sessions are stamped with it at
   * sign-in; one whose stamp differs is signed out. Read-only here: an entity saved from a stale
   * read must never write an older version back.
   */
  @Setter(AccessLevel.NONE)
  @Column(name = "credentials_version", nullable = false, insertable = false, updatable = false)
  private long credentialsVersion;

  @Column(name = "created_at", nullable = false, updatable = false)
  private OffsetDateTime createdAt;

  @Column(name = "updated_at", nullable = false)
  private OffsetDateTime updatedAt;

  @PrePersist
  protected void onCreate() {
    OffsetDateTime now = OffsetDateTime.now();
    this.createdAt = now;
    this.updatedAt = now;
  }

  @PreUpdate
  protected void onUpdate() {
    this.updatedAt = OffsetDateTime.now();
  }

  @Override
  public String toString() {
    return "User{"
        + "id="
        + id
        + ", email='"
        + email
        + '\''
        + ", displayName='"
        + displayName
        + '\''
        + ", avatarUrl='"
        + avatarUrl
        + '\''
        + ", timezone='"
        + timezone
        + '\''
        + ", accountStatus="
        + accountStatus
        + ", emailVerifiedAt="
        + emailVerifiedAt
        + ", createdAt="
        + createdAt
        + ", updatedAt="
        + updatedAt
        + '}';
  }
}

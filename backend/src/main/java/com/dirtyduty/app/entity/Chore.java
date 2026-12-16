package com.dirtyduty.app.entity;

import com.dirtyduty.app.entity.enums.ChorePriority;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(
    name = "chores",
    uniqueConstraints =
        @UniqueConstraint(
            name = "uq_chore_id_household",
            columnNames = {"id", "household_id"}))
@Getter
@Setter
@NoArgsConstructor
public class Chore {

  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  @Column(name = "id", nullable = false, updatable = false)
  private UUID id;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "household_id", nullable = false)
  private Household household;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "category_id")
  private ChoreCategory category;

  @Column(name = "title", nullable = false, length = 160)
  private String title;

  @Column(name = "description")
  private String description;

  @Enumerated(EnumType.STRING)
  @Column(name = "default_priority", nullable = false, length = 20)
  private ChorePriority defaultPriority = ChorePriority.NORMAL;

  @Column(name = "difficulty", nullable = false)
  private short difficulty = 1;

  @Column(name = "estimated_minutes")
  private Integer estimatedMinutes;

  @Column(name = "requires_verification", nullable = false)
  private boolean requiresVerification;

  /** Reminder level (E13): OFF, FRIENDLY, STANDARD, AGGRESSIVE or INTENSE. */
  @Column(name = "reminder_mode", nullable = false, length = 20)
  private String reminderMode = "STANDARD";

  @Column(name = "is_active", nullable = false)
  private boolean active = true;

  @Column(name = "archived_at")
  private OffsetDateTime archivedAt;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "created_by_user_id", nullable = false)
  private User createdByUser;

  /**
   * Edit version for optimistic locking, checked explicitly by chore edits (not JPA {@code
   * Version}, so background generation never makes an open edit form stale). Every chore has one,
   * with or without a schedule. Bumped by every chore edit, pause or activation, and when a member
   * leaving changes the chore's people.
   */
  @Column(name = "version", nullable = false)
  private long version;

  @Column(name = "created_at", nullable = false, updatable = false)
  private OffsetDateTime createdAt;

  @Column(name = "updated_at", nullable = false)
  private OffsetDateTime updatedAt;

  @PrePersist
  protected void onCreate() {
    OffsetDateTime now = OffsetDateTime.now();
    createdAt = now;
    updatedAt = now;
  }

  @PreUpdate
  protected void onUpdate() {
    updatedAt = OffsetDateTime.now();
  }
}

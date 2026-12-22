package com.dirtyduty.app.analytics;

import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Who may open Insights: an active account whose verified email is in INSIGHTS_ADMIN_EMAILS
 * (comma-separated, trimmed, case-insensitive; empty means nobody). The list is never logged.
 */
@Component
public class InsightsAccess {
  private final Set<String> adminEmails;

  public InsightsAccess(@Value("${app.insights.admin-emails:}") String adminEmails) {
    this.adminEmails =
        Arrays.stream(adminEmails == null ? new String[0] : adminEmails.split(","))
            .map(email -> email.trim().toLowerCase(Locale.ROOT))
            .filter(email -> !email.isEmpty())
            .collect(Collectors.toUnmodifiableSet());
  }

  public boolean isAdmin(User user) {
    return user != null
        && user.getAccountStatus() == AccountStatus.ACTIVE
        && user.getEmailVerifiedAt() != null
        && user.getEmail() != null
        && adminEmails.contains(user.getEmail().trim().toLowerCase(Locale.ROOT));
  }

  @Override
  public String toString() {
    return "InsightsAccess[" + adminEmails.size() + " admin(s)]";
  }
}

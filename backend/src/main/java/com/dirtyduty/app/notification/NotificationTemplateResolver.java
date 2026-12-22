package com.dirtyduty.app.notification;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class NotificationTemplateResolver {
  private static final Logger logger = LoggerFactory.getLogger(NotificationTemplateResolver.class);
  private static final Pattern VARIABLE = Pattern.compile("\\{([a-z][a-z0-9_]*)}");

  private final JdbcTemplate jdbc;

  /**
   * Optional event variable naming the templates to word it with (an {@code event_type} in
   * notification_templates), instead of the event's own type. The notification keeps its type.
   */
  public static final String TEMPLATE_EVENT_TYPE = "template_event_type";

  public NotificationTemplateResolver(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public ResolvedTemplate resolve(NotificationEvent event, UUID recipientUserId) {
    RecipientContext context =
        jdbc.queryForObject(
            """
                SELECT u.display_name,
                       COALESCE(p.notification_style_override,
                           CASE WHEN COALESCE(p.funny_notifications_enabled, FALSE) THEN 'FUNNY' END,
                           h.notification_style, 'NORMAL') AS style,
                       COALESCE(p.competitive_notifications_enabled, TRUE) AS competitive_enabled,
                       h.name AS household_name
                FROM users u
                LEFT JOIN notification_preferences p ON p.user_id=u.id
                LEFT JOIN household_memberships hm
                    ON hm.user_id=u.id AND hm.household_id=? AND hm.status='ACTIVE'
                LEFT JOIN households h ON h.id=hm.household_id
                WHERE u.id=?
                """,
            (rs, row) ->
                new RecipientContext(
                    rs.getString("display_name"), rs.getString("style"),
                    rs.getBoolean("competitive_enabled"), rs.getString("household_name")),
            event.householdId(),
            recipientUserId);

    if ("COMPETITIVE".equals(event.category()) && !context.competitiveEnabled()) {
      return null;
    }

    // A reminder may ask for another set of wording (F53: an overdue reminder for a job whose
    // deadline came from "Needs doing"); without enabled rows for it, the event's own is used.
    String wording = event.variables() == null ? null : event.variables().get(TEMPLATE_EVENT_TYPE);
    Template override = wording == null ? null : template(wording, context.style());
    Template template = override != null ? override : template(event.type(), context.style());
    if (template == null) {
      logger.debug(
          "No enabled notification template for event type {} and style {}",
          event.type(),
          context.style());
      return null;
    }

    Map<String, String> variables = new HashMap<>();
    if (event.variables() != null) {
      variables.putAll(event.variables());
    }
    if (event.actorUserId() != null) {
      String actorName =
          jdbc.queryForObject(
              "SELECT display_name FROM users WHERE id=?", String.class, event.actorUserId());
      // People are named by first name in notification copy, as in the app; a new member is
      // named in full, since the household doesn't know them yet.
      variables.put(
          "user_name",
          "HOUSEHOLD_JOINED".equals(event.type()) && actorName != null && !actorName.isBlank()
              ? actorName.strip()
              : PersonNames.firstName(actorName));
    } else {
      variables.putIfAbsent("user_name", PersonNames.firstName(context.displayName()));
    }
    if (context.householdName() != null) {
      variables.put("household_name", context.householdName());
    }

    String title = event.variables() == null ? null : event.variables().get("notification_title");
    String message =
        event.variables() == null ? null : event.variables().get("notification_message");
    if (override != null) {
      try {
        return new ResolvedTemplate(
            title == null ? render(override.title(), variables) : title,
            message == null ? render(override.message(), variables) : message);
      } catch (IllegalStateException e) {
        // A wording row that can't be filled in never costs the reminder: use the event's own.
        logger.warn("Notification wording {} failed to render; using {}", wording, event.type());
        template = template(event.type(), context.style());
        if (template == null) {
          return null;
        }
      }
    }
    return new ResolvedTemplate(
        title == null ? render(template.title(), variables) : title,
        message == null ? render(template.message(), variables) : message);
  }

  public boolean hasEnabledTemplate(String eventType, UUID householdId, UUID recipientUserId) {
    Boolean exists =
        jdbc.queryForObject(
            """
                SELECT EXISTS(
                    SELECT 1
                    FROM notification_templates t
                    WHERE t.event_type=? AND t.enabled=TRUE
                      AND t.style IN (
                          'SYSTEM',
                          COALESCE((
                              SELECT COALESCE(p.notification_style_override,
                                  CASE WHEN COALESCE(p.funny_notifications_enabled, FALSE)
                                       THEN 'FUNNY' END,
                                  h.notification_style, 'NORMAL')
                              FROM users u
                              LEFT JOIN notification_preferences p ON p.user_id=u.id
                              LEFT JOIN household_memberships hm
                                  ON hm.user_id=u.id AND hm.household_id=? AND hm.status='ACTIVE'
                              LEFT JOIN households h ON h.id=hm.household_id
                              WHERE u.id=?
                          ), 'NORMAL')
                      )
                )
                """,
            Boolean.class,
            eventType,
            householdId,
            recipientUserId);
    return Boolean.TRUE.equals(exists);
  }

  private String render(String content, Map<String, String> variables) {
    Matcher matcher = VARIABLE.matcher(content);
    StringBuffer rendered = new StringBuffer();
    while (matcher.find()) {
      String value = variables.get(matcher.group(1));
      if (value == null) {
        throw new IllegalStateException(
            "Missing notification template variable: " + matcher.group(1));
      }
      matcher.appendReplacement(rendered, Matcher.quoteReplacement(value));
    }
    matcher.appendTail(rendered);
    return rendered.toString();
  }

  private Template template(String eventType, String style) {
    return jdbc.query(
        """
            SELECT title_template, message_template
            FROM notification_templates
            WHERE event_type=? AND enabled=TRUE AND style IN ('SYSTEM', ?)
            ORDER BY CASE WHEN style=? THEN 0 ELSE 1 END, random()
            LIMIT 1
            """,
        rs ->
            rs.next()
                ? new Template(rs.getString("title_template"), rs.getString("message_template"))
                : null,
        eventType,
        style,
        style);
  }

  public record ResolvedTemplate(String title, String message) {}

  private record Template(String title, String message) {}

  private record RecipientContext(
      String displayName, String style, boolean competitiveEnabled, String householdName) {}
}

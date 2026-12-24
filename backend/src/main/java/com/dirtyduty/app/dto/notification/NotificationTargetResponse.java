package com.dirtyduty.app.dto.notification;

/** Whether what a notification opens (a post, a list, a chore, a request) is still there. */
public record NotificationTargetResponse(boolean available) {}

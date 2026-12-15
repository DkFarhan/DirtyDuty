package com.dirtyduty.app.dto.chore;

/**
 * Whether the household has any chore (active or paused, not archived). A new household with none
 * shows "Start with the basics" instead of its empty states. {@code personalWeek}: the viewer's
 * counted and done chores in the open Progress week, the same numbers as Home's "Your week" (My
 * Chores' done count).
 */
public record ChoreStatusResponse(boolean hasChores, DashboardResponse.PersonalWeek personalWeek) {}

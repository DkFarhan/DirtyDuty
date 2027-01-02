package com.dirtyduty.app.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.ops.OpsSignals.Job;
import com.dirtyduty.app.progress.BadgeService;
import com.dirtyduty.app.progress.ProgressReconciler;
import com.dirtyduty.app.progress.ProgressScoringService;
import com.dirtyduty.app.service.AwayModeService;
import com.dirtyduty.app.service.BoardPostService;
import com.dirtyduty.app.service.BoardSeriesScheduler;
import com.dirtyduty.app.service.OccurrenceGenerationScheduler;
import com.dirtyduty.app.service.OccurrenceService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.transaction.PlatformTransactionManager;

/** The hourly jobs tell {@link OpsSignals} how each pass went, so {@link OpsAlerts} sees them. */
class HourlyJobSignalsTest {
  private final UUID household = UUID.randomUUID();
  private final RuntimeException failure = new IllegalStateException("failed");

  @Test
  void turnPlanningCountsAFailedHouseholdAndAFinishedPass() {
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    OccurrenceService occurrences = mock(OccurrenceService.class);
    when(jdbc.queryForList(anyString(), eq(UUID.class))).thenReturn(List.of(household));
    doThrow(failure).when(occurrences).generateHousehold(household);
    OccurrenceGenerationScheduler job =
        new OccurrenceGenerationScheduler(
            jdbc, occurrences, mock(AwayModeService.class), mock(TaskScheduler.class), true, 0);

    assertFailuresAddedBy(Job.TURN_PLANNING, job::scheduledRun, true);
  }

  /** Someone deletes their household while the pass runs: nothing went wrong. */
  @Test
  void turnPlanningDoesNotCountAHouseholdDeletedMeanwhile() {
    AwayModeService away = mock(AwayModeService.class);
    when(away.householdsNeedingMaintenance()).thenReturn(List.of(household));
    doThrow(new ResourceNotFoundException("Household not found.")).when(away).maintain(household);
    OccurrenceGenerationScheduler job =
        new OccurrenceGenerationScheduler(
            mock(JdbcTemplate.class),
            mock(OccurrenceService.class),
            away,
            mock(TaskScheduler.class),
            true,
            0);

    int before = OpsSignals.shared().status(Job.TURN_PLANNING).failures();
    job.scheduledRun();
    assertThat(OpsSignals.shared().status(Job.TURN_PLANNING).failures()).isEqualTo(before);
  }

  @Test
  void repeatingPostsCountAFailedHouseholdAndAFinishedPass() {
    BoardPostService posts = mock(BoardPostService.class);
    when(posts.seriesHouseholdsDue(anyInt())).thenReturn(List.of(household));
    doThrow(failure).when(posts).advanceHousehold(household);

    assertFailuresAddedBy(
        Job.BOARD_SERIES, new BoardSeriesScheduler(posts, true)::scheduledRun, true);
  }

  @Test
  void aPointsCheckThatCannotRunIsAFailureAndNotAFinishedPass() {
    JdbcTemplate jdbc =
        mock(
            JdbcTemplate.class,
            call -> {
              throw failure;
            });
    ProgressReconciler job =
        new ProgressReconciler(
            jdbc,
            mock(ProgressScoringService.class),
            mock(BadgeService.class),
            mock(TaskScheduler.class),
            mock(PlatformTransactionManager.class),
            true,
            0,
            1);

    assertFailuresAddedBy(Job.POINTS_CHECK, job::scheduledRun, false);
  }

  private static void assertFailuresAddedBy(Job job, Runnable pass, boolean finishes) {
    int failures = OpsSignals.shared().status(job).failures();
    Instant before = Instant.now();

    assertThat(catchThrowable(pass::run)).isNull();

    OpsSignals.JobStatus status = OpsSignals.shared().status(job);
    assertThat(status.failures()).isEqualTo(failures + 1);
    assertThat(status.lastSuccess() != null && !status.lastSuccess().isBefore(before))
        .isEqualTo(finishes);
  }
}

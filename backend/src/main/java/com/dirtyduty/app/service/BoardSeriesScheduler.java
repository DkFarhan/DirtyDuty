package com.dirtyduty.app.service;

import com.dirtyduty.app.ops.OpsSignals;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Gives every repeating Board event its next date (C1) within the hour after the current one goes
 * Past, even when nobody opens the Board, so that date's reminders are still ahead when they're
 * planned. Board reads do the same on demand.
 *
 * <p>Each household runs in its own short transaction through the {@link BoardPostService} proxy,
 * so one household's failure is logged and the rest go on. A pass handles at most {@link #BATCH}
 * households; the next pass picks up the rest.
 */
@Component
public class BoardSeriesScheduler {
  private static final Logger log = LoggerFactory.getLogger(BoardSeriesScheduler.class);
  static final int BATCH = 500;

  private final BoardPostService boardPostService;
  private final boolean enabled;

  public BoardSeriesScheduler(
      BoardPostService boardPostService,
      @Value("${app.board.series.enabled:true}") boolean enabled) {
    this.boardPostService = boardPostService;
    this.enabled = enabled;
  }

  @Scheduled(cron = "${app.board.series.cron:0 2 * * * *}")
  public void scheduledRun() {
    if (enabled) {
      OpsSignals.shared().track(OpsSignals.Job.BOARD_SERIES, this::run);
    }
  }

  /** Advances every household with a series date due. Returns how many it handled. */
  public int run() {
    List<UUID> householdIds = boardPostService.seriesHouseholdsDue(BATCH);
    int handled = 0;
    for (UUID householdId : householdIds) {
      try {
        if (boardPostService.advanceHousehold(householdId)) {
          handled++;
        }
      } catch (RuntimeException exception) {
        log.warn(
            "Repeating Board events could not advance for household {}", householdId, exception);
        OpsSignals.shared().failed(OpsSignals.Job.BOARD_SERIES, exception);
      }
    }
    return handled;
  }
}

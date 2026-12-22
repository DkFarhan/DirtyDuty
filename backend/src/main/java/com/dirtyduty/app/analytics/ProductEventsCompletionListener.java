package com.dirtyduty.app.analytics;

import com.dirtyduty.app.progress.ChoreCompletedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Hears a completion while its transaction is still open (a plain listener, not an after-commit
 * one), so {@link ProductEvents} can register its own after-commit write: a completion that rolls
 * back never counts as someone's first.
 */
@Component
public class ProductEventsCompletionListener {
  private final ProductEvents productEvents;

  public ProductEventsCompletionListener(ProductEvents productEvents) {
    this.productEvents = productEvents;
  }

  @EventListener
  public void onChoreCompleted(ChoreCompletedEvent event) {
    productEvents.completed(event.completionId());
  }
}

package dev.learning.inventory;

import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Each reservation is processed in its own transaction; a failed item cannot undo others. */
@Component
class ReservationExpiry {
  private static final Logger log = LoggerFactory.getLogger(ReservationExpiry.class);
  private final InventoryService service;
  private final boolean enabled;
  private final int batchSize;
  private final io.micrometer.core.instrument.MeterRegistry metrics;

  ReservationExpiry(
      InventoryService service,
      io.micrometer.core.instrument.MeterRegistry metrics,
      @Value("${inventory.expiry.enabled:true}") boolean enabled,
      @Value("${inventory.expiry.batch-size:100}") int batchSize) {
    if (batchSize < 1 || batchSize > 1000)
      throw new IllegalArgumentException("Invalid expiry batch size");
    this.service = service;
    this.metrics = metrics;
    this.enabled = enabled;
    this.batchSize = batchSize;
  }

  @Scheduled(fixedDelayString = "${inventory.expiry.interval-ms:5000}")
  void scheduled() {
    if (enabled) sweep();
  }

  int sweep() {
    List<UUID> due = service.dueReservations(batchSize);
    int changed = 0;
    for (UUID id : due) {
      try {
        boolean expired = service.expire(id);
        if (expired) changed++;
        metrics
            .counter("inventory.expiry.items", "outcome", expired ? "expired" : "unchanged")
            .increment();
      } catch (RuntimeException ex) {
        metrics.counter("inventory.expiry.items", "outcome", "failed").increment();
        log.warn("Expiry deferred for reservation {} ({})", id, ex.getClass().getSimpleName());
      }
    }
    metrics.counter("inventory.expiry.sweeps").increment();
    return changed;
  }
}

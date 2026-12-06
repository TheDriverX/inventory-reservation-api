package dev.learning.inventory;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "reservations")
public class Reservation {
  enum Status {
    PENDING,
    CONFIRMED,
    CANCELLED,
    EXPIRED
  }

  @Id UUID id;

  @Column(nullable = false)
  UUID productId;

  @Column(nullable = false)
  int quantity;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  Status status;

  @Column(nullable = false, length = 128, unique = true)
  String idempotencyKey;

  @Column(nullable = false)
  Instant createdAt;

  @Column(nullable = false)
  Instant updatedAt;

  @Column(nullable = false)
  Instant expiresAt;

  protected Reservation() {}
}

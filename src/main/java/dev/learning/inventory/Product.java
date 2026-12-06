package dev.learning.inventory;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "products")
public class Product {
  @Id UUID id;

  @Column(nullable = false, length = 120)
  String name;

  @Column(nullable = false)
  long availableStock;

  @Column(nullable = false)
  Instant createdAt;

  @Column(nullable = false)
  Instant updatedAt;

  protected Product() {}
}

package dev.learning.inventory;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(timeout = 20)
public class InventoryService {
  private final EntityManager em;

  private final Clock clock;
  private final Duration ttl;

  public InventoryService(
      EntityManager em, Clock clock, @Value("${inventory.reservation-ttl:PT15M}") Duration ttl) {
    if (ttl.isNegative() || ttl.isZero() || ttl.compareTo(Duration.ofDays(1)) > 0)
      throw new IllegalArgumentException("Reservation TTL must be positive and at most one day");
    this.em = em;
    this.clock = clock;
    this.ttl = ttl;
  }

  public Product createProduct(Api.ProductRequest request) {
    Product product = new Product();
    product.id = UUID.randomUUID();
    product.name = request.name().trim();
    product.availableStock = request.availableStock();
    product.createdAt = product.updatedAt = clock.instant();
    em.persist(product);
    return product;
  }

  @Transactional(readOnly = true)
  public Product product(UUID id) {
    return required(Product.class, id);
  }

  public record ProductPage(List<Api.ProductView> items, int page, int size, boolean hasNext) {}

  @Transactional(readOnly = true)
  public ProductPage products(int page, int size) {
    List<Product> rows =
        em.createQuery("from Product order by createdAt, id", Product.class)
            .setFirstResult(page * size)
            .setMaxResults(size + 1)
            .getResultList();
    return new ProductPage(
        rows.stream().limit(size).map(Api.ProductView::of).toList(),
        page,
        size,
        rows.size() > size);
  }

  @Transactional(readOnly = true)
  public Reservation reservation(UUID id) {
    return required(Reservation.class, id);
  }

  public Api.Creation reserve(String key, Api.ReservationRequest request) {
    if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}"))
      throw new Api.Failure(
          HttpStatus.BAD_REQUEST, "INVALID_KEY", "Provide a 1-128 character ASCII idempotency key");
    Product product = em.find(Product.class, request.productId(), LockModeType.PESSIMISTIC_WRITE);
    if (product == null) {
      boolean keyExists =
          !em.createQuery(
                  "select r.id from Reservation r where r.idempotencyKey = :key", UUID.class)
              .setParameter("key", key)
              .getResultList()
              .isEmpty();
      if (keyExists) {
        throw new Api.Failure(
            HttpStatus.CONFLICT, "KEY_REUSED", "Key belongs to a different request");
      }
      throw new Api.Failure(HttpStatus.NOT_FOUND, "NOT_FOUND", "Product not found");
    }
    UUID id = UUID.randomUUID();
    Instant now = clock.instant();
    // ON CONFLICT waits for the competing transaction and leaves this transaction usable.
    int inserted =
        em.createNativeQuery(
                "INSERT INTO"
                    + " reservations(id,product_id,quantity,status,idempotency_key,created_at,updated_at,expires_at)"
                    + " VALUES (:id,:product,:quantity,'PENDING',:key,:now,:now,:expiry) ON"
                    + " CONFLICT (idempotency_key) DO NOTHING")
            .setParameter("now", now)
            .setParameter("expiry", now.plus(ttl))
            .setParameter("id", id)
            .setParameter("product", product.id)
            .setParameter("quantity", request.quantity())
            .setParameter("key", key)
            .executeUpdate();
    if (inserted == 0) {
      Reservation original =
          em.createQuery("from Reservation where idempotencyKey = :key", Reservation.class)
              .setParameter("key", key)
              .getSingleResult();
      if (!original.productId.equals(request.productId())
          || original.quantity != request.quantity())
        throw new Api.Failure(
            HttpStatus.CONFLICT, "KEY_REUSED", "Key belongs to a different request");
      return new Api.Creation(original, false);
    }
    if (product.availableStock < request.quantity())
      throw new Api.Failure(
          HttpStatus.CONFLICT, "INSUFFICIENT_STOCK", "Insufficient available stock");
    product.availableStock -= request.quantity();
    product.updatedAt = clock.instant();
    em.flush();
    afterStockDeduction();
    event(id, "RESERVED");
    return new Api.Creation(required(Reservation.class, id), true);
  }

  // Test spy seam, executed after the stock write and before transaction commit.
  void afterStockDeduction() {}

  public Reservation transition(UUID id, Reservation.Status target) {
    if (target != Reservation.Status.CONFIRMED && target != Reservation.Status.CANCELLED)
      throw new IllegalArgumentException("Unsupported transition");
    Reservation reservation = required(Reservation.class, id);
    // All mutations lock product before reservation. Refresh observes a waiting competitor's
    // commit.
    Product product = em.find(Product.class, reservation.productId, LockModeType.PESSIMISTIC_WRITE);
    em.refresh(reservation, LockModeType.PESSIMISTIC_WRITE);
    // At the exact deadline expiry wins. Return EXPIRED so the release can commit;
    // throwing a runtime conflict here would roll that release back.
    if (expireLocked(reservation, product)) return reservation;
    if (reservation.status == Reservation.Status.EXPIRED) return reservation;
    if (reservation.status == target) return reservation;
    if (reservation.status != Reservation.Status.PENDING)
      throw new Api.Failure(
          HttpStatus.CONFLICT, "INVALID_TRANSITION", "Reservation has a different terminal status");
    reservation.status = target;
    reservation.updatedAt = clock.instant();
    if (target == Reservation.Status.CANCELLED) {
      product.availableStock += reservation.quantity;
      product.updatedAt = clock.instant();
    }
    event(reservation.id, target.name());
    return reservation;
  }

  @Transactional(readOnly = true)
  public List<UUID> dueReservations(int limit) {
    return em.createQuery(
            "select r.id from Reservation r where r.status = :status "
                + "and r.expiresAt <= :now order by r.expiresAt, r.id",
            UUID.class)
        .setParameter("status", Reservation.Status.PENDING)
        .setParameter("now", clock.instant())
        .setMaxResults(limit)
        .getResultList();
  }

  public boolean expire(UUID id) {
    Reservation r = required(Reservation.class, id);
    Product p = em.find(Product.class, r.productId, LockModeType.PESSIMISTIC_WRITE);
    em.refresh(r, LockModeType.PESSIMISTIC_WRITE);
    return expireLocked(r, p);
  }

  private boolean expireLocked(Reservation r, Product p) {
    if (r.status != Reservation.Status.PENDING || clock.instant().isBefore(r.expiresAt))
      return false;
    r.status = Reservation.Status.EXPIRED;
    r.updatedAt = clock.instant();
    p.availableStock += r.quantity;
    p.updatedAt = clock.instant();
    event(r.id, "EXPIRED");
    return true;
  }

  void event(UUID id, String type) {
    em.createNativeQuery(
            "INSERT INTO reservation_events(reservation_id,event_type,occurred_at) "
                + "VALUES (:id,:type,:now)")
        .setParameter("id", id)
        .setParameter("type", type)
        .setParameter("now", clock.instant())
        .executeUpdate();
  }

  public record EventView(long id, String type, Instant occurredAt) {}

  @Transactional(readOnly = true)
  public List<EventView> events(UUID id) {
    required(Reservation.class, id);
    @SuppressWarnings("unchecked")
    List<Object[]> rows =
        em.createNativeQuery(
                "SELECT id,event_type,occurred_at FROM "
                    + "reservation_events WHERE reservation_id=:id ORDER BY id")
            .setParameter("id", id)
            .getResultList();
    return rows.stream()
        .map(
            row ->
                new EventView(((Number) row[0]).longValue(), (String) row[1], eventInstant(row[2])))
        .toList();
  }

  private Instant eventInstant(Object value) {
    if (value instanceof Instant instant) return instant;
    if (value instanceof java.time.OffsetDateTime offset) return offset.toInstant();
    if (value instanceof java.sql.Timestamp timestamp) return timestamp.toInstant();
    throw new IllegalStateException("Unsupported event timestamp mapping");
  }

  private <T> T required(Class<T> type, UUID id) {
    T value = em.find(type, id);
    if (value == null)
      throw new Api.Failure(HttpStatus.NOT_FOUND, "NOT_FOUND", type.getSimpleName() + " not found");
    return value;
  }
}

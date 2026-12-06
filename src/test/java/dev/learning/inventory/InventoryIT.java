package dev.learning.inventory;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntFunction;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;

@org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate
@Testcontainers
@Import(InventoryIT.TestTime.class)
@SpringBootTest(
    properties = "inventory.expiry.enabled=false",
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class InventoryIT {
  @Container static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", postgres::getJdbcUrl);
    r.add("spring.datasource.username", postgres::getUsername);
    r.add("spring.datasource.password", postgres::getPassword);
  }

  @Autowired TestRestTemplate http;
  @Autowired JdbcTemplate jdbc;
  @Autowired MutableClock clock;
  @Autowired ReservationExpiry expiry;

  @TestConfiguration
  static class TestTime {
    @Bean
    @Primary
    MutableClock testClock() {
      return new MutableClock();
    }
  }

  static class MutableClock extends Clock {
    final AtomicReference<Instant> now =
        new AtomicReference<>(Instant.parse("2026-01-01T00:00:00Z"));

    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    public Clock withZone(ZoneId zone) {
      return Clock.fixed(instant(), zone);
    }

    public Instant instant() {
      return now.get();
    }

    void advance(Duration duration) {
      now.updateAndGet(t -> t.plus(duration));
    }

    void resetTime() {
      now.set(Instant.parse("2026-01-01T00:00:00Z"));
    }
  }

  @MockitoSpyBean InventoryService service;

  @BeforeEach
  void clean() {
    reset(service);
    clock.resetTime();
    jdbc.execute("TRUNCATE reservation_events, reservations, products");
  }

  UUID product(long stock) {
    var response =
        http.postForEntity(
            "/api/v1/products",
            new Api.ProductRequest("Synthetic notebook", stock),
            Api.ProductView.class);
    assertThat(response.getStatusCode().value()).isEqualTo(201);
    return response.getBody().id();
  }

  ResponseEntity<Api.ReservationView> reserve(UUID product, int quantity, String key) {
    HttpHeaders headers = new HttpHeaders();
    headers.set("Idempotency-Key", key);
    return http.exchange(
        "/api/v1/reservations",
        HttpMethod.POST,
        new HttpEntity<>(new Api.ReservationRequest(product, quantity), headers),
        Api.ReservationView.class);
  }

  ResponseEntity<String> rawReserve(UUID product, int quantity, String key) {
    HttpHeaders headers = new HttpHeaders();
    if (key != null) headers.set("Idempotency-Key", key);
    return http.exchange(
        "/api/v1/reservations",
        HttpMethod.POST,
        new HttpEntity<>(new Api.ReservationRequest(product, quantity), headers),
        String.class);
  }

  long stock(UUID id) {
    return jdbc.queryForObject("SELECT available_stock FROM products WHERE id=?", Long.class, id);
  }

  long count() {
    return jdbc.queryForObject("SELECT count(*) FROM reservations", Long.class);
  }

  ResponseEntity<String> transition(UUID id, String action) {
    return http.postForEntity("/api/v1/reservations/" + id + "/" + action, null, String.class);
  }

  @Test
  void validationAndMissingResources() {
    for (Api.ProductRequest request :
        List.of(new Api.ProductRequest("", 1L), new Api.ProductRequest("x", -1L))) {
      assertThat(
              http.postForEntity("/api/v1/products", request, String.class).getStatusCode().value())
          .isEqualTo(400);
    }
    for (String resource : List.of("products", "reservations"))
      assertThat(
              http.getForEntity("/api/v1/" + resource + "/" + UUID.randomUUID(), String.class)
                  .getStatusCode()
                  .value())
          .isEqualTo(404);
    UUID p = product(10);
    for (String key : Arrays.asList(null, "bad key", "x".repeat(129)))
      assertThat(rawReserve(p, 1, key).getStatusCode().value()).isEqualTo(400);
    assertThat(rawReserve(p, 0, "zero").getStatusCode().value()).isEqualTo(400);
    assertThat(rawReserve(UUID.randomUUID(), 1, "missing").getStatusCode().value()).isEqualTo(404);
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
    for (String body :
        List.of(
            "{",
            "{\"name\":\"x\",\"availableStock\":1.5}",
            "{\"name\":\"x\",\"availableStock\":1,\"extra\":true}"))
      assertThat(
              http.postForEntity("/api/v1/products", new HttpEntity<>(body, headers), String.class)
                  .getStatusCode()
                  .value())
          .isEqualTo(400);
  }

  @Test
  void reserveAndReplay() {
    UUID p = product(10);
    var first = reserve(p, 3, "same");
    assertThat(first.getStatusCode().value()).isEqualTo(201);
    var retry = reserve(p, 3, "same");
    assertThat(retry.getStatusCode().value()).isEqualTo(200);
    assertThat(retry.getBody()).isEqualTo(first.getBody());
    assertThat(stock(p)).isEqualTo(7);
    assertThat(count()).isEqualTo(1);
    assertThat(
            http.getForEntity(
                    "/api/v1/reservations/" + first.getBody().id(), Api.ReservationView.class)
                .getBody())
        .isEqualTo(first.getBody());
    assertThat(rawReserve(p, 4, "same").getStatusCode().value()).isEqualTo(409);
    assertThat(rawReserve(UUID.randomUUID(), 3, "same").getStatusCode().value()).isEqualTo(409);
    UUID other = product(10);
    assertThat(rawReserve(other, 3, "same").getStatusCode().value()).isEqualTo(409);
    assertThat(stock(other)).isEqualTo(10);
  }

  @Test
  void insufficientStockRollsBackClaim() {
    UUID p = product(2);
    var response = rawReserve(p, 3, "insufficient");
    assertThat(response.getStatusCode().value()).isEqualTo(409);
    assertThat(response.getBody()).contains("INSUFFICIENT_STOCK");
    assertThat(stock(p)).isEqualTo(2);
    assertThat(count()).isZero();
    assertThat(reserve(p, 2, "insufficient").getStatusCode().value()).isEqualTo(201);
  }

  @Test
  void lifecycle() {
    UUID p = product(10);
    UUID confirmed = reserve(p, 3, "confirmed").getBody().id();
    assertThat(transition(confirmed, "confirm").getStatusCode().value()).isEqualTo(200);
    assertThat(transition(confirmed, "confirm").getStatusCode().value()).isEqualTo(200);
    assertThat(transition(confirmed, "cancel").getStatusCode().value()).isEqualTo(409);
    assertThat(stock(p)).isEqualTo(7);
    UUID cancelled = reserve(p, 2, "cancelled").getBody().id();
    assertThat(transition(cancelled, "cancel").getStatusCode().value()).isEqualTo(200);
    assertThat(transition(cancelled, "cancel").getStatusCode().value()).isEqualTo(200);
    assertThat(transition(cancelled, "confirm").getStatusCode().value()).isEqualTo(409);
    assertThat(stock(p)).isEqualTo(7);
  }

  @Test
  void rollbackAfterStockWrite() {
    UUID p = product(10);
    doThrow(new IllegalStateException("controlled test failure"))
        .when(service)
        .afterStockDeduction();
    assertThat(rawReserve(p, 3, "rollback").getStatusCode().value()).isEqualTo(500);
    assertThat(stock(p)).isEqualTo(10);
    assertThat(count()).isZero();
    reset(service);
    assertThat(reserve(p, 3, "rollback").getStatusCode().value()).isEqualTo(201);
  }

  // Workers wait before making HTTP calls, so no database connection is held at the barrier.
  <T> List<T> concurrent(int workers, IntFunction<T> operation) throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(workers);
    CountDownLatch ready = new CountDownLatch(workers), start = new CountDownLatch(1);
    List<Future<T>> futures = new ArrayList<>();
    try {
      for (int i = 0; i < workers; i++) {
        int index = i;
        futures.add(
            executor.submit(
                () -> {
                  ready.countDown();
                  if (!start.await(10, TimeUnit.SECONDS)) throw new AssertionError("start timeout");
                  return operation.apply(index);
                }));
      }
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      List<T> results = new ArrayList<>();
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
      for (Future<T> future : futures)
        results.add(future.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS));
      return results;
    } finally {
      start.countDown();
      futures.forEach(f -> f.cancel(true));
      executor.shutdownNow();
      assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
    }
  }

  @Test
  void overselling() throws Exception {
    UUID p = product(10);
    var results = concurrent(50, i -> rawReserve(p, 1, "buyer-" + i));
    assertThat(results.stream().filter(r -> r.getStatusCode().value() == 201).count())
        .isEqualTo(10);
    assertThat(
            results.stream()
                .filter(
                    r ->
                        r.getStatusCode().value() == 409
                            && r.getBody().contains("INSUFFICIENT_STOCK"))
                .count())
        .isEqualTo(40);
    assertThat(stock(p)).isZero();
    assertThat(count()).isEqualTo(10);
  }

  @Test
  void concurrentSameKey() throws Exception {
    UUID p = product(10);
    var results = concurrent(20, i -> reserve(p, 2, "shared"));
    assertThat(results.stream().filter(r -> r.getStatusCode().value() == 201).count()).isEqualTo(1);
    assertThat(results.stream().filter(r -> r.getStatusCode().value() == 200).count())
        .isEqualTo(19);
    assertThat(results.stream().map(r -> r.getBody().id()).distinct().count()).isEqualTo(1);
    assertThat(stock(p)).isEqualTo(8);
    assertThat(count()).isEqualTo(1);
  }

  @Test
  void concurrentKeyWithDifferentProducts() throws Exception {
    UUID a = product(10), b = product(10);
    var results = concurrent(2, i -> rawReserve(i == 0 ? a : b, 2, "cross-product"));
    assertThat(results.stream().map(r -> r.getStatusCode().value()).toList())
        .containsExactlyInAnyOrder(201, 409);
    assertThat(stock(a) + stock(b)).isEqualTo(18);
    assertThat(count()).isEqualTo(1);
  }

  @Test
  void confirmCancelRace() throws Exception {
    UUID p = product(10), id = reserve(p, 3, "race").getBody().id();
    var results =
        concurrent(2, i -> transition(id, i == 0 ? "confirm" : "cancel").getStatusCode().value());
    assertThat(results).containsExactlyInAnyOrder(200, 409);
    String status =
        jdbc.queryForObject("SELECT status FROM reservations WHERE id=?", String.class, id);
    assertThat(stock(p)).isEqualTo(status.equals("CANCELLED") ? 10 : 7);
  }

  @Test
  void concurrentCancellationRestoresOnce() throws Exception {
    UUID p = product(10), id = reserve(p, 3, "cancel-race").getBody().id();
    assertThat(concurrent(10, i -> transition(id, "cancel").getStatusCode().value()))
        .containsOnly(200);
    assertThat(stock(p)).isEqualTo(10);
  }

  String status(UUID id) {
    return jdbc.queryForObject("SELECT status FROM reservations WHERE id=?", String.class, id);
  }

  long eventCount(UUID id, String type) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM reservation_events WHERE reservation_id=? AND event_type=?",
        Long.class,
        id,
        type);
  }

  @Test
  void expiryAtDeadlineReleasesOnce() {
    UUID p = product(10), id = reserve(p, 3, "expiry").getBody().id();
    clock.advance(Duration.ofMinutes(15).minusMillis(1));
    assertThat(expiry.sweep()).isZero();
    assertThat(stock(p)).isEqualTo(7);
    clock.advance(Duration.ofMillis(1));
    assertThat(expiry.sweep()).isEqualTo(1);
    assertThat(expiry.sweep()).isZero();
    assertThat(status(id)).isEqualTo("EXPIRED");
    assertThat(stock(p)).isEqualTo(10);
    assertThat(eventCount(id, "EXPIRED")).isEqualTo(1);
    assertThat(reserve(p, 3, "expiry").getBody().status()).isEqualTo(Reservation.Status.EXPIRED);
    assertThat(count()).isEqualTo(1);
    assertThat(stock(p)).isEqualTo(10);
  }

  @Test
  void confirmAtDeadlineExpiresBeforeScheduler() {
    UUID p = product(10), id = reserve(p, 3, "late-confirm").getBody().id();
    clock.advance(Duration.ofMinutes(15));
    var response = transition(id, "confirm");
    assertThat(response.getStatusCode().value()).isEqualTo(409);
    assertThat(response.getBody()).contains("RESERVATION_EXPIRED");
    assertThat(status(id)).isEqualTo("EXPIRED");
    assertThat(stock(p)).isEqualTo(10);
    assertThat(eventCount(id, "CONFIRMED")).isZero();
    assertThat(eventCount(id, "EXPIRED")).isEqualTo(1);
  }

  @Test
  void confirmBeforeDeadlineRemainsConfirmed() {
    UUID p = product(10), id = reserve(p, 3, "early-confirm").getBody().id();
    clock.advance(Duration.ofMinutes(14));
    assertThat(transition(id, "confirm").getBody()).contains("CONFIRMED");
    clock.advance(Duration.ofMinutes(2));
    assertThat(expiry.sweep()).isZero();
    assertThat(stock(p)).isEqualTo(7);
    assertThat(status(id)).isEqualTo("CONFIRMED");
  }

  @Test
  void concurrentExpiryWorkersReleaseOnce() throws Exception {
    UUID p = product(10), id = reserve(p, 3, "workers").getBody().id();
    clock.advance(Duration.ofMinutes(15));
    assertThat(
            concurrent(10, i -> service.expire(id)).stream().filter(Boolean::booleanValue).count())
        .isEqualTo(1);
    assertThat(stock(p)).isEqualTo(10);
    assertThat(eventCount(id, "EXPIRED")).isEqualTo(1);
  }

  @Test
  void expiryConfirmCancelRace() throws Exception {
    UUID p = product(10), id = reserve(p, 3, "three-way").getBody().id();
    clock.advance(Duration.ofMinutes(15));
    var results =
        concurrent(
            3,
            i -> {
              if (i == 0) return service.expire(id) ? "expired" : "unchanged";
              var response = transition(id, i == 1 ? "confirm" : "cancel");
              assertThat(response.getStatusCode().value()).isEqualTo(409);
              assertThat(response.getBody()).contains("RESERVATION_EXPIRED");
              return "EXPIRED";
            });
    assertThat(results).hasSize(3);
    assertThat(status(id)).isEqualTo("EXPIRED");
    assertThat(stock(p)).isEqualTo(10);
    assertThat(eventCount(id, "EXPIRED")).isEqualTo(1);
  }

  @Test
  void eventHistoryContainsCommittedTransitionsOnly() {
    UUID p = product(10), id = reserve(p, 3, "history").getBody().id();
    reserve(p, 3, "history");
    transition(id, "cancel");
    transition(id, "cancel");
    var response = http.getForEntity("/api/v1/reservations/" + id + "/events", String.class);
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    assertThat(response.getBody()).contains("RESERVED", "CANCELLED");
    assertThat(eventCount(id, "RESERVED")).isEqualTo(1);
    assertThat(eventCount(id, "CANCELLED")).isEqualTo(1);
    assertThat(
            http.getForEntity("/api/v1/reservations/" + UUID.randomUUID() + "/events", String.class)
                .getStatusCode()
                .value())
        .isEqualTo(404);
  }

  @Test
  void failureAfterEventInsertRollsBackEverything() {
    UUID p = product(10);
    doAnswer(
            invocation -> {
              invocation.callRealMethod();
              throw new IllegalStateException("synthetic event failure");
            })
        .when(service)
        .event(any(UUID.class), eq("RESERVED"));
    assertThat(rawReserve(p, 3, "event-failure").getStatusCode().value()).isEqualTo(500);
    assertThat(stock(p)).isEqualTo(10);
    assertThat(count()).isZero();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM reservation_events", Long.class)).isZero();
    reset(service);
    assertThat(reserve(p, 3, "event-failure").getStatusCode().value()).isEqualTo(201);
  }

  @Test
  void failedExpiryCanBeRetriedWithoutLosingStock() {
    UUID p = product(10), id = reserve(p, 3, "expiry-failure").getBody().id();
    clock.advance(Duration.ofMinutes(15));
    doThrow(new IllegalStateException("synthetic expiry failure"))
        .when(service)
        .event(id, "EXPIRED");
    assertThat(expiry.sweep()).isZero();
    assertThat(stock(p)).isEqualTo(7);
    assertThat(status(id)).isEqualTo("PENDING");
    assertThat(eventCount(id, "EXPIRED")).isZero();
    reset(service);
    assertThat(expiry.sweep()).isEqualTo(1);
    assertThat(stock(p)).isEqualTo(10);
  }

  @Test
  void concurrentKeyWithDifferentQuantities() throws Exception {
    UUID p = product(10);
    var results = concurrent(2, i -> rawReserve(p, i + 1, "quantity-race"));
    assertThat(results.stream().map(r -> r.getStatusCode().value()).toList())
        .containsExactlyInAnyOrder(201, 409);
    long reserved =
        jdbc.queryForObject(
            "SELECT quantity FROM reservations WHERE idempotency_key='quantity-race'", Long.class);
    assertThat(stock(p)).isEqualTo(10 - reserved);
    assertThat(count()).isEqualTo(1);
  }

  @Test
  void lockTimeoutIsRetryableAndDoesNotClaimKey() throws Exception {
    UUID p = product(10);
    try (var connection = jdbc.getDataSource().getConnection()) {
      connection.setAutoCommit(false);
      try (var statement =
          connection.prepareStatement("SELECT id FROM products WHERE id=? FOR UPDATE")) {
        statement.setObject(1, p);
        try (var rows = statement.executeQuery()) {
          assertThat(rows.next()).isTrue();
        }
      }
      var response = rawReserve(p, 2, "lock-retry");
      assertThat(response.getStatusCode().value()).isEqualTo(503);
      assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("1");
      assertThat(response.getBody()).contains("TEMPORARY_CONTENTION");
      connection.rollback();
    }
    assertThat(stock(p)).isEqualTo(10);
    assertThat(count()).isZero();
    assertThat(reserve(p, 2, "lock-retry").getStatusCode().value()).isEqualTo(201);
  }
}

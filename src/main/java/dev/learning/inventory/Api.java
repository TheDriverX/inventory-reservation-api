package dev.learning.inventory;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestController
@RequestMapping("/api/v1")
public class Api {
  record ProductRequest(
      @NotBlank @Size(max = 120) String name, @NotNull @PositiveOrZero Long availableStock) {}

  record ReservationRequest(@NotNull UUID productId, @NotNull @Positive Integer quantity) {}

  record ProductView(
      UUID id, String name, long availableStock, Instant createdAt, Instant updatedAt) {
    static ProductView of(Product p) {
      return new ProductView(p.id, p.name, p.availableStock, p.createdAt, p.updatedAt);
    }
  }

  record ReservationView(
      UUID id,
      UUID productId,
      int quantity,
      Reservation.Status status,
      Instant createdAt,
      Instant updatedAt,
      Instant expiresAt) {
    static ReservationView of(Reservation r) {
      return new ReservationView(
          r.id, r.productId, r.quantity, r.status, r.createdAt, r.updatedAt, r.expiresAt);
    }
  }

  record Creation(Reservation reservation, boolean created) {}

  private final InventoryService service;

  public Api(InventoryService service) {
    this.service = service;
  }

  @PostMapping("/products")
  ResponseEntity<ProductView> create(@Valid @RequestBody ProductRequest request) {
    ProductView product = ProductView.of(service.createProduct(request));
    return ResponseEntity.created(URI.create("/api/v1/products/" + product.id())).body(product);
  }

  @GetMapping("/products/{id}")
  ProductView product(@PathVariable UUID id) {
    return ProductView.of(service.product(id));
  }

  @GetMapping("/products")
  InventoryService.ProductPage products(
      @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
    return service.products(page, size);
  }

  @PostMapping("/reservations")
  ResponseEntity<ReservationView> reserve(
      @RequestHeader(value = "Idempotency-Key", required = false) String key,
      @Valid @RequestBody ReservationRequest request) {
    Creation result = service.reserve(key, request);
    return ResponseEntity.status(result.created() ? 201 : 200)
        .location(URI.create("/api/v1/reservations/" + result.reservation().id))
        .body(ReservationView.of(result.reservation()));
  }

  @GetMapping("/reservations/{id}")
  ReservationView reservation(@PathVariable UUID id) {
    return ReservationView.of(service.reservation(id));
  }

  @GetMapping("/reservations/{id}/events")
  java.util.List<InventoryService.EventView> events(@PathVariable UUID id) {
    return service.events(id);
  }

  @PostMapping("/reservations/{id}/confirm")
  ReservationView confirm(@PathVariable UUID id) {
    return transitionView(id, Reservation.Status.CONFIRMED);
  }

  @PostMapping("/reservations/{id}/cancel")
  ReservationView cancel(@PathVariable UUID id) {
    return transitionView(id, Reservation.Status.CANCELLED);
  }

  private ReservationView transitionView(UUID id, Reservation.Status target) {
    Reservation result = service.transition(id, target);
    // Service transaction has committed the expiry release before reporting a conflict.
    if (result.status == Reservation.Status.EXPIRED)
      throw new Failure(
          HttpStatus.CONFLICT, "RESERVATION_EXPIRED", "Reservation deadline has passed");
    return ReservationView.of(result);
  }

  static class Failure extends RuntimeException {
    final HttpStatus status;
    final String code;

    Failure(HttpStatus status, String code, String message) {
      super(message);
      this.status = status;
      this.code = code;
    }
  }
}

@RestControllerAdvice
class Errors extends ResponseEntityExceptionHandler {
  private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(Errors.class);

  record ErrorBody(int status, String code, String message) {}

  @ExceptionHandler(Api.Failure.class)
  ResponseEntity<Object> failure(Api.Failure ex) {
    return ResponseEntity.status(ex.status)
        .body(new ErrorBody(ex.status.value(), ex.code, ex.getMessage()));
  }

  @Override
  protected ResponseEntity<Object> handleExceptionInternal(
      Exception ex, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
    return new ResponseEntity<>(
        new ErrorBody(status.value(), "INVALID_REQUEST", "Request could not be processed"),
        headers,
        status);
  }

  @ExceptionHandler({
    org.springframework.dao.TransientDataAccessException.class,
    jakarta.persistence.LockTimeoutException.class,
    jakarta.persistence.PessimisticLockException.class,
    org.hibernate.exception.LockAcquisitionException.class
  })
  ResponseEntity<Object> contention(Exception ex) {
    return ResponseEntity.status(503)
        .header("Retry-After", "1")
        .body(new ErrorBody(503, "TEMPORARY_CONTENTION", "Please retry the same request"));
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<Object> unexpected(Exception ex) {
    log.error(
        "Unhandled server error requestId={} type={}",
        org.slf4j.MDC.get("requestId"),
        ex.getClass().getSimpleName());
    return ResponseEntity.internalServerError()
        .body(new ErrorBody(500, "INTERNAL_ERROR", "Unexpected server error"));
  }
}

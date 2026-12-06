CREATE TABLE products (
 id uuid PRIMARY KEY, name varchar(120) NOT NULL CHECK(length(trim(name)) > 0),
 available_stock bigint NOT NULL CHECK(available_stock >= 0),
 created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL
);
CREATE TABLE reservations (
 id uuid PRIMARY KEY, product_id uuid NOT NULL REFERENCES products(id),
 quantity integer NOT NULL CHECK(quantity > 0),
 status varchar(16) NOT NULL CHECK(status IN ('PENDING','CONFIRMED','CANCELLED')),
 idempotency_key varchar(128) NOT NULL CONSTRAINT reservations_key_unique UNIQUE,
 created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL
);
CREATE INDEX reservations_product_idx ON reservations(product_id);

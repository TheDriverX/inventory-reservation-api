ALTER TABLE reservations ADD COLUMN expires_at timestamptz;
UPDATE reservations SET expires_at = created_at + interval '15 minutes';
ALTER TABLE reservations ALTER COLUMN expires_at SET NOT NULL;
ALTER TABLE reservations DROP CONSTRAINT reservations_status_check;
ALTER TABLE reservations ADD CONSTRAINT reservations_status_check
 CHECK(status IN ('PENDING','CONFIRMED','CANCELLED','EXPIRED'));
CREATE INDEX reservations_expiry_idx ON reservations(expires_at, id) WHERE status = 'PENDING';

CREATE TABLE reservation_events (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 reservation_id uuid NOT NULL REFERENCES reservations(id),
 event_type varchar(16) NOT NULL CHECK(event_type IN ('RESERVED','CONFIRMED','CANCELLED','EXPIRED')),
 occurred_at timestamptz NOT NULL,
 CONSTRAINT reservation_event_unique UNIQUE(reservation_id, event_type)
);

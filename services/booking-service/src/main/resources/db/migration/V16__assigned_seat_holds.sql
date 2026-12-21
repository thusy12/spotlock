ALTER TABLE offering DROP CONSTRAINT offering_seat_map_check;
ALTER TABLE offering ADD CONSTRAINT offering_seat_map_check CHECK (
    CASE WHEN type = 'SEATED_EVENT' THEN
        seat_map IS NOT NULL AND jsonb_typeof(seat_map) = 'array'
        AND jsonb_array_length(seat_map) = capacity
    ELSE seat_map IS NULL END
);

ALTER TABLE booking_hold
    ADD COLUMN seat_id text,
    ADD COLUMN seat_zone text,
    ADD COLUMN version bigint NOT NULL DEFAULT 0,
    ADD CONSTRAINT single_seat CHECK (
        (seat_id IS NULL AND seat_zone IS NULL) OR
        (seat_id IS NOT NULL AND seat_zone IS NOT NULL AND quantity = 1)
    );
GRANT UPDATE (version) ON booking_hold TO spotlock_booking_runtime;

-- Released and expired holds retain their seat for idempotent retries.
CREATE UNIQUE INDEX occupied_seat ON booking_hold (tenant_id, slot_id, seat_id)
    WHERE seat_id IS NOT NULL AND status IN ('ACTIVE', 'CONVERTED');

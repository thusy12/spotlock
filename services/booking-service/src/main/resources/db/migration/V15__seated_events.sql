ALTER TABLE offering DROP CONSTRAINT offering_type_check;
ALTER TABLE offering
    ADD COLUMN seat_map jsonb,
    ADD CONSTRAINT offering_type_check CHECK (type IN ('TIMED_ENTRY', 'CLASS', 'SEATED_EVENT')),
    ADD CONSTRAINT offering_seat_map_check CHECK (
        CASE WHEN type = 'SEATED_EVENT' THEN
            status = 'DRAFT' AND seat_map IS NOT NULL AND jsonb_typeof(seat_map) = 'array'
            AND jsonb_array_length(seat_map) = capacity
        ELSE seat_map IS NULL END
    );

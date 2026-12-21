ALTER TABLE offering
    ADD COLUMN sale_id uuid,
    ADD COLUMN sale_ends_at timestamptz,
    ADD CONSTRAINT sale_window CHECK ((sale_id IS NULL) = (sale_ends_at IS NULL));

ALTER TABLE booking_hold ADD COLUMN admission_id uuid;
CREATE UNIQUE INDEX one_hold_per_admission ON booking_hold(tenant_id, admission_id)
    WHERE admission_id IS NOT NULL;

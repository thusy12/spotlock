ALTER TABLE booking_hold ADD COLUMN sale_id uuid;
CREATE INDEX sold_by_sale ON booking_hold (tenant_id, sale_id)
    WHERE sale_id IS NOT NULL AND status = 'CONVERTED';

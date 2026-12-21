-- Local demo and CI only. Running this twice preserves existing holds.
DO $$
DECLARE
    business uuid := gen_random_uuid();
    hall uuid := gen_random_uuid();
    event_id uuid := gen_random_uuid();
    starts timestamptz := date_trunc('day', now()) + interval '2 days 18 hours';
BEGIN
    IF EXISTS (SELECT 1 FROM tenant WHERE slug = 'demo-hall') THEN
        RETURN;
    END IF;
    INSERT INTO tenant (id, slug, name, country, currency, time_zone)
    VALUES (business, 'demo-hall', 'Demo Hall', 'LK', 'LKR', 'Asia/Colombo');
    INSERT INTO venue (tenant_id, id, name, address, time_zone)
    VALUES (business, hall, 'Jazz Hall', 'Colombo', 'Asia/Colombo');
    INSERT INTO offering (tenant_id, id, venue_id, type, name, description, duration_minutes,
                          capacity, max_per_order, status, price_tiers, seat_map)
    SELECT business, event_id, hall, 'SEATED_EVENT', 'Colombo Jazz Night', 'Choose a seat for the evening set.',
           90, 24, 1, 'PUBLISHED',
           '[{"name":"Floor","price":{"amount":0,"currency":"LKR"}},
             {"name":"Balcony","price":{"amount":0,"currency":"LKR"}}]'::jsonb,
           jsonb_agg(jsonb_build_object('id', r || n, 'section', section, 'row', r, 'number', n,
                     'zone', section, 'accessible', r = 'A' AND n IN (1, 6)) ORDER BY r, n)
    FROM (VALUES ('Floor','A'), ('Floor','B'), ('Balcony','C'), ('Balcony','D')) AS layout(section, r)
    CROSS JOIN generate_series(1,6) AS seats(n);
    INSERT INTO slot (tenant_id, id, offering_id, starts_at, ends_at, capacity, status)
    VALUES (business, gen_random_uuid(), event_id, starts, starts + interval '90 minutes', 24, 'OPEN');
END $$;

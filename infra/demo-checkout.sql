-- Optional local demo. Add a free class without changing any existing prices or bookings.
DO $$
DECLARE
    business uuid;
    studio uuid;
    activity uuid := gen_random_uuid();
BEGIN
    IF current_database() <> 'spotlock_booking' THEN
        RAISE EXCEPTION 'Expected the local spotlock_booking database';
    END IF;
    SELECT t.id, v.id INTO STRICT business, studio
    FROM tenant t JOIN venue v ON v.tenant_id = t.id
    WHERE t.slug = 'demo-studio' AND t.name = 'Demo Studio' AND v.name = 'Demo Studio';
    IF EXISTS (SELECT 1 FROM offering WHERE tenant_id = business AND name = 'Studio Tour') THEN
        RETURN;
    END IF;
    INSERT INTO offering (tenant_id, id, venue_id, type, name, description, duration_minutes,
                          capacity, max_per_order, status, price_tiers)
    VALUES (business, activity, studio, 'CLASS', 'Studio Tour', 'A free introduction to the pottery studio.',
            30, 24, 4, 'PUBLISHED', '[{"name":"Guest","price":{"amount":0,"currency":"LKR"}}]'::jsonb);
    INSERT INTO slot (tenant_id, id, offering_id, starts_at, ends_at, capacity, status)
    SELECT business, gen_random_uuid(), activity, start_time, start_time + interval '30 minutes', 24, 'OPEN'
    FROM (
        SELECT ((now() AT TIME ZONE 'Asia/Colombo')::date + d + TIME '11:00')
               AT TIME ZONE 'Asia/Colombo' AS start_time
        FROM generate_series(1, 14) AS days(d)
    ) AS sessions;
END $$;

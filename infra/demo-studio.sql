-- Local development only. No updates to existing businesses or bookings.
DO $$
DECLARE
    business uuid := gen_random_uuid();
    studio uuid := gen_random_uuid();
    activity uuid;
    item record;
BEGIN
    IF current_database() <> 'spotlock_booking' THEN
        RAISE EXCEPTION 'Expected the local spotlock_booking database';
    END IF;
    IF EXISTS (SELECT 1 FROM tenant WHERE slug = 'demo-studio') THEN
        RAISE NOTICE 'demo-studio already exists. No rows changed.';
        RETURN;
    END IF;
    INSERT INTO tenant (id, slug, name, country, currency, time_zone)
    VALUES (business, 'demo-studio', 'Demo Studio', 'LK', 'LKR', 'Asia/Colombo');
    INSERT INTO venue (tenant_id, id, name, address, time_zone)
    VALUES (business, studio, 'Demo Studio', 'Colombo, Sri Lanka', 'Asia/Colombo');
    FOR item IN SELECT * FROM (VALUES
        ('Clay & Wheel', 'Shape a small bowl on the pottery wheel. Beginners welcome.', 90, 8, 4500),
        ('Handbuilt Ceramics', 'Build a vase by hand using coiling and pinching techniques.', 60, 12, 3200),
        ('Paint a Mug', 'Choose a glaze and paint your own ceramic mug.', 45, 10, 2400)
    ) AS classes(title, summary, minutes, places, price) LOOP
        activity := gen_random_uuid();
        INSERT INTO offering (tenant_id, id, venue_id, type, name, description, duration_minutes,
                              capacity, max_per_order, status, price_tiers)
        VALUES (business, activity, studio, 'CLASS', item.title, item.summary, item.minutes,
                item.places, 4, 'PUBLISHED', jsonb_build_array(jsonb_build_object('name', 'Standard',
                'price', jsonb_build_object('amount', item.price, 'currency', 'LKR'))));
        INSERT INTO slot (tenant_id, id, offering_id, starts_at, ends_at, capacity, status)
        SELECT business, gen_random_uuid(), activity, start_time,
               start_time + make_interval(mins => item.minutes), item.places, 'OPEN'
        FROM (
            SELECT ((now() AT TIME ZONE 'Asia/Colombo')::date + d + time_of_day)
                   AT TIME ZONE 'Asia/Colombo' AS start_time
            FROM generate_series(1, 14) AS days(d)
            CROSS JOIN (VALUES (TIME '09:00'), (TIME '12:30'), (TIME '16:00')) AS times(time_of_day)
        ) AS sessions;
    END LOOP;
END $$;

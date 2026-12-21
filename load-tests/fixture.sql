-- Run once in a disposable, migrated booking database. Duplicate slugs abort the transaction.
DO $$
DECLARE
    business uuid := gen_random_uuid();
    hall uuid := gen_random_uuid();
    event_id uuid;
    starts timestamptz := now() + interval '2 days';
    profile record;
BEGIN
    INSERT INTO tenant (id, slug, name, country, currency, time_zone)
    VALUES (business, 'load-demo', 'Load Test', 'LK', 'LKR', 'Asia/Colombo');
    INSERT INTO venue (tenant_id, id, name, address, time_zone)
    VALUES (business, hall, 'Test Hall', 'Colombo', 'Asia/Colombo');
    FOR profile IN SELECT * FROM (VALUES ('race', 50), ('steady', 125000), ('spike', 50000)) AS cases(label, size)
    LOOP
        event_id := gen_random_uuid();
        INSERT INTO offering (tenant_id, id, venue_id, type, name, duration_minutes,
                              capacity, max_per_order, status, price_tiers)
        VALUES (business, event_id, hall, 'CLASS', profile.label, 90, profile.size, 1, 'PUBLISHED',
                '[{"name":"General","price":{"amount":0,"currency":"LKR"}}]');
        INSERT INTO slot (tenant_id, id, offering_id, starts_at, ends_at, capacity, status)
        VALUES (business, gen_random_uuid(), event_id, starts, starts + interval '90 minutes', profile.size, 'OPEN');
    END LOOP;
END $$;

SELECT o.name, s.tenant_id, s.offering_id, s.id AS slot_id
FROM slot s JOIN offering o ON o.tenant_id = s.tenant_id AND o.id = s.offering_id
JOIN tenant t ON t.id = s.tenant_id WHERE t.slug = 'load-demo';

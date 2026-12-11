\set ON_ERROR_STOP on

BEGIN;
SET LOCAL search_path = akoma, public;
SET LOCAL TIME ZONE 'Africa/Accra';
SET LOCAL akoma.import = 'on';
SET LOCAL akoma.actor = 'source-import';

DO $$
BEGIN
    IF NOT importing_source() THEN
        RAISE EXCEPTION 'Seeding requires the schema owner' USING ERRCODE = '42501';
    END IF;
END;
$$;

LOCK TABLE member, member_note, plan, plan_price, member_plan, trainer,
    class_type, class_session, booking, audit_log IN SHARE ROW EXCLUSIVE MODE;

DO $$
BEGIN
    IF EXISTS (SELECT FROM member) OR EXISTS (SELECT FROM member_note)
        OR EXISTS (SELECT FROM plan) OR EXISTS (SELECT FROM plan_price)
        OR EXISTS (SELECT FROM member_plan) OR EXISTS (SELECT FROM trainer)
        OR EXISTS (SELECT FROM class_type) OR EXISTS (SELECT FROM class_session)
        OR EXISTS (SELECT FROM booking) OR EXISTS (SELECT FROM audit_log) THEN
        RAISE EXCEPTION 'Seed requires an empty schema' USING ERRCODE = '55000';
    END IF;
END;
$$;

CREATE TEMP TABLE source_bookings (
    booking_id bigint PRIMARY KEY,
    member_name text NOT NULL,
    member_email text NOT NULL,
    member_phone text,
    current_plan text NOT NULL,
    class_name text NOT NULL,
    trainer text NOT NULL,
    class_capacity integer NOT NULL CHECK (class_capacity > 0),
    class_datetime timestamp NOT NULL,
    member_notes text
) ON COMMIT DROP;

CREATE TEMP TABLE source_plans (
    plan text PRIMARY KEY,
    price_ghs numeric(10,2) NOT NULL,
    billing text NOT NULL
) ON COMMIT DROP;

CREATE TEMP TABLE source_changes (
    member_email text NOT NULL,
    old_plan text NOT NULL,
    new_plan text NOT NULL,
    changed_on date NOT NULL,
    changed_by text,
    PRIMARY KEY (member_email, changed_on)
) ON COMMIT DROP;

\copy source_bookings FROM 'data/class_bookings.csv' WITH (FORMAT csv, HEADER true)
\copy source_plans FROM 'data/plans.csv' WITH (FORMAT csv, HEADER true)
\copy source_changes FROM 'data/plan_changes.csv' WITH (FORMAT csv, HEADER true)

UPDATE source_bookings SET
    member_name = btrim(member_name), member_email = lower(btrim(member_email)),
    member_phone = nullif(btrim(member_phone), ''), current_plan = btrim(current_plan),
    class_name = btrim(class_name), trainer = btrim(trainer),
    member_notes = nullif(btrim(member_notes), '');
UPDATE source_plans SET plan = btrim(plan), billing = btrim(billing);
UPDATE source_changes SET
    member_email = lower(btrim(member_email)), old_plan = btrim(old_plan),
    new_plan = btrim(new_plan), changed_by = nullif(btrim(changed_by), '');

DO $$
BEGIN
    IF NOT EXISTS (SELECT FROM source_bookings) OR NOT EXISTS (SELECT FROM source_plans) THEN
        RAISE EXCEPTION 'Bookings and plans exports must not be empty';
    END IF;
    IF EXISTS (SELECT FROM source_bookings GROUP BY member_email
        HAVING count(DISTINCT member_name) > 1 OR count(DISTINCT member_phone) > 1
            OR count(DISTINCT current_plan) > 1 OR count(DISTINCT member_notes) > 1) THEN
        RAISE EXCEPTION 'Conflicting details for the same member email';
    END IF;
    IF EXISTS (SELECT FROM source_bookings GROUP BY class_name, trainer, class_datetime
        HAVING count(DISTINCT class_capacity) > 1) THEN
        RAISE EXCEPTION 'Conflicting capacities for the same source session';
    END IF;
    IF EXISTS (SELECT FROM source_plans
        WHERE billing NOT IN ('per month', 'per class', 'per 10 classes')) THEN
        RAISE EXCEPTION 'Unsupported source billing basis';
    END IF;
    IF EXISTS (SELECT FROM source_bookings b
        WHERE NOT EXISTS (SELECT FROM source_plans p WHERE p.plan = b.current_plan))
        OR EXISTS (SELECT FROM source_changes c
            WHERE NOT EXISTS (SELECT FROM source_bookings b WHERE b.member_email = c.member_email)
                OR NOT EXISTS (SELECT FROM source_plans p WHERE p.plan = c.old_plan)
                OR NOT EXISTS (SELECT FROM source_plans p WHERE p.plan = c.new_plan)) THEN
        RAISE EXCEPTION 'Source membership references an unknown member or plan';
    END IF;
    IF EXISTS (
        SELECT FROM (
            SELECT *, lag(new_plan) OVER (PARTITION BY member_email ORDER BY changed_on) AS previous_plan
            FROM source_changes
        ) c WHERE previous_plan IS NOT NULL AND old_plan <> previous_plan
    ) OR EXISTS (
        SELECT FROM (
            SELECT DISTINCT ON (member_email) member_email, new_plan
            FROM source_changes ORDER BY member_email, changed_on DESC
        ) c JOIN source_bookings b USING (member_email) WHERE c.new_plan <> b.current_plan
    ) THEN
        RAISE EXCEPTION 'Plan changes contradict the preceding change or exported current plan';
    END IF;
    IF (SELECT to_jsonb(b) - 'booking_id' FROM source_bookings b WHERE booking_id = 6)
        IS DISTINCT FROM (SELECT to_jsonb(b) - 'booking_id' FROM source_bookings b WHERE booking_id = 95) THEN
        RAISE EXCEPTION 'Bookings 6 and 95 no longer match; review the duplicate repair';
    END IF;
    IF (SELECT array_agg(booking_id ORDER BY booking_id) FROM source_bookings
        WHERE class_name = 'Strength' AND trainer = 'Priscilla O.'
            AND class_datetime = timestamp '2025-02-07 12:00')
        IS DISTINCT FROM ARRAY[86,87,88,89,90,91,92,93,94]::bigint[]
        OR (SELECT class_capacity FROM source_bookings WHERE booking_id = 94) IS DISTINCT FROM 8
        OR (SELECT member_email FROM source_bookings WHERE booking_id = 94) IS DISTINCT FROM 'esi.q@example.com' THEN
        RAISE EXCEPTION 'Strength source conflict changed; review the capacity repair';
    END IF;
END;
$$;

INSERT INTO plan (name, billing_basis, pack_size)
SELECT plan, CASE billing
    WHEN 'per month' THEN 'MONTHLY'
    WHEN 'per class' THEN 'PER_CLASS'
    WHEN 'per 10 classes' THEN 'CLASS_PACK'
END, CASE WHEN billing = 'per 10 classes' THEN 10 END
FROM source_plans ORDER BY plan;

INSERT INTO plan_price (plan_id, amount_ghs, valid_from)
SELECT p.plan_id, s.price_ghs, NULL
FROM source_plans s JOIN plan p ON p.name = s.plan ORDER BY p.plan_id;

INSERT INTO member (full_name, email, phone, plan_history_known_from)
SELECT max(b.member_name), b.member_email, max(b.member_phone),
    coalesce((SELECT min(c.changed_on)::timestamp AT TIME ZONE 'Africa/Accra'
        FROM source_changes c WHERE c.member_email = b.member_email),
        timestamptz '2025-02-28 00:00+00')
FROM source_bookings b GROUP BY b.member_email ORDER BY b.member_email;

INSERT INTO member_note (member_id, body, created_at, created_by)
SELECT m.member_id, max(b.member_notes), NULL, NULL
FROM source_bookings b JOIN member m ON m.email = b.member_email
WHERE b.member_notes IS NOT NULL GROUP BY m.member_id ORDER BY m.member_id;

INSERT INTO member_plan (member_id, plan_id, valid_from, valid_to, effective_changed_by)
SELECT m.member_id, p.plan_id, c.changed_on::timestamp AT TIME ZONE 'Africa/Accra',
    lead(c.changed_on) OVER (PARTITION BY c.member_email ORDER BY c.changed_on)::timestamp
        AT TIME ZONE 'Africa/Accra', c.changed_by
FROM source_changes c JOIN member m ON m.email = c.member_email
JOIN plan p ON p.name = c.new_plan ORDER BY m.member_id, c.changed_on;

INSERT INTO member_plan (member_id, plan_id, valid_from, effective_changed_by)
SELECT m.member_id, p.plan_id, m.plan_history_known_from, NULL
FROM (SELECT DISTINCT member_email, current_plan FROM source_bookings) b
JOIN member m ON m.email = b.member_email JOIN plan p ON p.name = b.current_plan
WHERE NOT EXISTS (SELECT FROM source_changes c WHERE c.member_email = b.member_email)
ORDER BY m.member_id;

INSERT INTO trainer (name) SELECT DISTINCT trainer FROM source_bookings ORDER BY trainer;
INSERT INTO class_type (name) SELECT DISTINCT class_name FROM source_bookings ORDER BY class_name;

INSERT INTO class_session (class_type_id, trainer_id, starts_at, capacity, delivery_mode)
SELECT DISTINCT ct.class_type_id, t.trainer_id, b.class_datetime AT TIME ZONE 'Africa/Accra',
    b.class_capacity, 'IN_PERSON'
FROM source_bookings b JOIN trainer t ON t.name = b.trainer
JOIN class_type ct ON ct.name = b.class_name
ORDER BY 3, 1, 2;

INSERT INTO booking (booking_id, member_id, session_id, booked_at, status)
SELECT b.booking_id, m.member_id, s.session_id, NULL,
    CASE WHEN b.booking_id = 94 THEN 'CANCELLED' ELSE 'CONFIRMED' END
FROM source_bookings b JOIN member m ON m.email = b.member_email
JOIN class_type ct ON ct.name = b.class_name JOIN trainer t ON t.name = b.trainer
JOIN class_session s ON s.class_type_id = ct.class_type_id AND s.trainer_id = t.trainer_id
    AND s.starts_at = b.class_datetime AT TIME ZONE 'Africa/Accra'
WHERE b.booking_id <> 95 ORDER BY b.booking_id;

-- Synthetic fixtures: IDs 1001+, separate names and audit attribution.
SET LOCAL akoma.actor = 'fixture-seed';

INSERT INTO member (member_id, full_name, email, plan_history_known_from) VALUES
    (1001, '[Fixture] Never Booked', 'fixture.never@example.com', '2025-01-01 00:00+00'),
    (1002, '[Fixture] Membership Gap', 'fixture.gap@example.com', '2025-01-01 00:00+00'),
    (1003, '[Fixture] Known Booking', 'fixture.known@example.com', '2025-01-01 00:00+00');

INSERT INTO member_plan (member_plan_id, member_id, plan_id, valid_from, valid_to, effective_changed_by)
SELECT f.period_id, f.member_id, p.plan_id, f.valid_from, f.valid_to, '[Fixture] Staff'
FROM (VALUES
    (1001, 1003, 'MONTHLY', timestamptz '2025-01-01 00:00+00', timestamptz '2025-01-31 00:00+00'),
    (1002, 1003, 'CLASS_PACK', timestamptz '2025-01-31 00:00+00', NULL),
    (1003, 1002, 'MONTHLY', timestamptz '2025-01-01 00:00+00', timestamptz '2025-01-15 00:00+00'),
    (1004, 1002, 'CLASS_PACK', timestamptz '2025-02-01 00:00+00', NULL)
) AS f(period_id, member_id, plan_name, valid_from, valid_to)
JOIN plan p ON p.name = f.plan_name;

INSERT INTO trainer (trainer_id, name) VALUES
    (1001, '[Fixture] Trainer'), (1002, '[Fixture] Unbooked Trainer');
INSERT INTO class_type (class_type_id, name) VALUES (1001, '[Fixture] Mobility');

INSERT INTO class_session (session_id, class_type_id, trainer_id, starts_at, capacity, delivery_mode, join_url) VALUES
    (1001, 1001, 1001, '2025-02-21 09:00+00', 2, 'IN_PERSON', NULL),
    (1002, 1001, 1002, '2025-02-22 09:00+00', 4, 'VIRTUAL', 'https://example.com/akoma/fixture'),
    (1003, 1001, 1001, '2025-02-28 09:00+00', 4, 'IN_PERSON', NULL),
    (1004, 1001, 1001, '2025-03-01 00:00+00', 4, 'IN_PERSON', NULL),
    (1005, 1001, 1001, '2025-03-02 09:00+00', 4, 'IN_PERSON', NULL),
    (1006, 1001, 1001, '2025-03-03 09:00+00', 2, 'IN_PERSON', NULL),
    (1007, 1001, 1001, '2025-03-04 09:00+00', 2, 'IN_PERSON', NULL),
    (1008, 1001, 1001, '2025-03-08 00:00+00', 4, 'IN_PERSON', NULL);

INSERT INTO booking (booking_id, member_id, session_id, booked_at, status) VALUES
    (1001, 1003, 1001, '2025-02-20 10:00+00', 'CONFIRMED'),
    (1002, 1003, 1005, '2025-02-28 10:00+00', 'CONFIRMED'),
    (1003, 1002, 1005, '2025-02-28 10:00+00', 'CANCELLED'),
    (1004, 1003, 1006, '2025-02-28 10:00+00', 'CONFIRMED'),
    (1005, 1003, 1007, '2025-02-28 10:00+00', 'CONFIRMED'),
    (1006, 1002, 1007, '2025-02-28 10:00+00', 'CONFIRMED');

DO $$
DECLARE
    table_name text;
    key_name text;
BEGIN
    FOR table_name, key_name IN SELECT * FROM (VALUES
        ('member', 'member_id'), ('member_note', 'note_id'), ('plan', 'plan_id'),
        ('plan_price', 'plan_price_id'), ('member_plan', 'member_plan_id'),
        ('trainer', 'trainer_id'), ('class_type', 'class_type_id'),
        ('class_session', 'session_id'), ('booking', 'booking_id')
    ) AS identities(table_name, key_name) LOOP
        EXECUTE format('SELECT setval(pg_get_serial_sequence(%L, %L), coalesce(max(%I), 1), count(*) > 0) FROM %I',
            'akoma.' || table_name, key_name, key_name, table_name);
    END LOOP;
END;
$$;

COMMIT;

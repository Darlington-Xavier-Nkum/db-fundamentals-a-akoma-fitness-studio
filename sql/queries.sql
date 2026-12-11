-- 1. Current occupancy for every February session, including empty sessions.
SELECT s.session_id, ct.name AS class_name, s.starts_at, s.capacity,
    count(b.booking_id) AS confirmed_bookings,
    round(100.0 * count(b.booking_id) / s.capacity, 2) AS occupancy_percent,
    statement_timestamp() AS evaluated_at
FROM akoma.class_session s JOIN akoma.class_type ct USING (class_type_id)
LEFT JOIN akoma.booking b ON b.session_id = s.session_id AND b.status = 'CONFIRMED'
WHERE s.starts_at >= timestamptz '2025-02-01 00:00+00' AND s.starts_at < timestamptz '2025-03-01 00:00+00'
GROUP BY s.session_id, ct.name, s.starts_at, s.capacity
ORDER BY s.starts_at, s.session_id;

-- 2. Rank trainers by confirmed February reservations, retaining zero-booking trainers.
WITH totals AS (
    SELECT t.trainer_id, t.name, count(b.booking_id) AS confirmed_bookings
    FROM akoma.trainer t
    LEFT JOIN akoma.class_session s ON s.trainer_id = t.trainer_id
        AND s.starts_at >= timestamptz '2025-02-01 00:00+00' AND s.starts_at < timestamptz '2025-03-01 00:00+00'
    LEFT JOIN akoma.booking b ON b.session_id = s.session_id AND b.status = 'CONFIRMED'
    GROUP BY t.trainer_id, t.name
)
SELECT trainer_id, name, confirmed_bookings,
    dense_rank() OVER (ORDER BY confirmed_bookings DESC) AS booking_rank
FROM totals ORDER BY confirmed_bookings DESC, name, trainer_id;

-- 3. Members without a confirmed session in the final 30 days, including never-booked members.
SELECT m.member_id, m.full_name, m.email
FROM akoma.member m
WHERE NOT EXISTS (
    SELECT FROM akoma.booking b JOIN akoma.class_session s USING (session_id)
    WHERE b.member_id = m.member_id AND b.status = 'CONFIRMED'
        AND s.starts_at >= timestamptz '2025-01-30 00:00+00' AND s.starts_at < timestamptz '2025-03-01 00:00+00'
)
ORDER BY m.full_name, m.member_id;

-- 4. Kwame's booking states and recorded changes, with the original reservation-time plan where known.
SELECT m.full_name, h.*
FROM akoma.member m CROSS JOIN LATERAL akoma.booking_history(m.member_id) h
WHERE m.email = 'kwame.o@example.com'
ORDER BY h.booking_id, h.event_id;

-- 5. Yaa's plan at Accra midnight on 1 February, distinguishing unknown history from no active plan.
SELECT m.full_name, timestamptz '2025-02-01 00:00+00' AS requested_at, p.plan_name, p.plan_status
FROM akoma.member m
CROSS JOIN LATERAL akoma.membership_at(m.member_id, timestamptz '2025-02-01 00:00+00') p
WHERE m.email = 'yaa.b@example.com';

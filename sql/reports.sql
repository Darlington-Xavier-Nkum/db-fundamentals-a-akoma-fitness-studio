BEGIN;

CREATE OR REPLACE FUNCTION akoma.membership_at(target_member_id bigint, lookup_time timestamptz)
RETURNS TABLE (plan_name text, plan_status text)
LANGUAGE sql STABLE
SET search_path = pg_catalog, akoma, pg_temp
AS $$
    SELECT p.name, CASE
        WHEN lookup_time IS NULL THEN 'UNKNOWN_TIME'
        WHEN m.plan_history_known_from IS NULL OR lookup_time < m.plan_history_known_from THEN 'UNKNOWN_HISTORY'
        WHEN mp.member_plan_id IS NULL THEN 'NO_ACTIVE_PLAN'
        ELSE 'KNOWN'
    END
    FROM member m
    LEFT JOIN member_plan mp ON mp.member_id = m.member_id
        AND lookup_time >= m.plan_history_known_from
        AND lookup_time >= mp.valid_from AND (mp.valid_to IS NULL OR lookup_time < mp.valid_to)
    LEFT JOIN plan p ON p.plan_id = mp.plan_id
    WHERE m.member_id = target_member_id;
$$;

CREATE OR REPLACE FUNCTION akoma.booking_history(target_member_id bigint)
RETURNS TABLE (
    booking_id bigint, event_id bigint, event text, recorded_at timestamptz, changed_by text,
    session_id bigint, class_name text, session_starts_at timestamptz, status text,
    previous_session_id bigint, previous_status text, booked_at timestamptz,
    plan_at_booking text, plan_status text,
    current_session_id bigint, current_session_starts_at timestamptz, current_status text
)
LANGUAGE sql STABLE
SET search_path = pg_catalog, akoma, pg_temp
AS $$
    WITH events AS (
        SELECT b.booking_id, b.booked_at, b.session_id AS current_session_id, b.status AS current_status,
            a.audit_id, a.operation, a.changed_at, a.changed_by, a.old_values,
            coalesce(a.new_values, a.old_values) AS snapshot
        FROM booking b JOIN audit_log a ON a.entity_type = 'booking' AND a.record_id = b.booking_id
        WHERE b.member_id = target_member_id
    )
    SELECT e.booking_id, e.audit_id,
        CASE WHEN e.operation = 'INSERT' AND e.changed_by = 'source-import' THEN 'IMPORT'
            WHEN e.operation = 'INSERT' AND e.changed_by = 'fixture-seed' THEN 'FIXTURE'
            ELSE e.operation END,
        e.changed_at, e.changed_by, (e.snapshot ->> 'session_id')::bigint,
        coalesce(ct.name, deleted_type.snapshot ->> 'name'),
        (session_state.snapshot ->> 'starts_at')::timestamptz, e.snapshot ->> 'status',
        (e.old_values ->> 'session_id')::bigint, e.old_values ->> 'status', e.booked_at,
        membership.plan_name, membership.plan_status,
        e.current_session_id, current_session.starts_at, e.current_status
    FROM events e
    LEFT JOIN LATERAL (
        SELECT coalesce(a.new_values, a.old_values) AS snapshot
        FROM audit_log a WHERE a.entity_type = 'class_session'
            AND a.record_id = (e.snapshot ->> 'session_id')::bigint AND a.audit_id <= e.audit_id
        ORDER BY a.audit_id DESC LIMIT 1
    ) session_state ON true
    LEFT JOIN class_type ct ON ct.class_type_id = (session_state.snapshot ->> 'class_type_id')::bigint
    LEFT JOIN LATERAL (
        SELECT coalesce(a.new_values, a.old_values) AS snapshot
        FROM audit_log a WHERE a.entity_type = 'class_type'
            AND a.record_id = (session_state.snapshot ->> 'class_type_id')::bigint
        ORDER BY a.audit_id DESC LIMIT 1
    ) deleted_type ON ct.class_type_id IS NULL
    JOIN class_session current_session ON current_session.session_id = e.current_session_id
    CROSS JOIN LATERAL membership_at(target_member_id, e.booked_at) membership
    ORDER BY e.booking_id, e.audit_id;
$$;

REVOKE ALL ON FUNCTION akoma.membership_at(bigint, timestamptz), akoma.booking_history(bigint) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION akoma.membership_at(bigint, timestamptz), akoma.booking_history(bigint) TO akoma_app;

COMMIT;

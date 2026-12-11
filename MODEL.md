# Akoma Fitness Studio: Data Model

## Conceptual ERD

```mermaid
erDiagram
    MEMBER ||--o{ MEMBER_NOTE : has
    MEMBER ||--o{ MEMBER_PLAN : holds
    PLAN ||--o{ MEMBER_PLAN : defines
    PLAN ||--o{ PLAN_PRICE : has
    CLASS_TYPE ||--o{ CLASS_SESSION : describes
    TRAINER ||--o{ CLASS_SESSION : leads
    MEMBER ||--o{ BOOKING : makes
    CLASS_SESSION ||--o{ BOOKING : receives
    AUDIT_LOG
```

## Logical ERD

```mermaid
erDiagram
    MEMBER {
        bigint member_id PK
        text full_name
        text email UK
        text phone
        boolean is_active
        timestamptz plan_history_known_from
    }
    MEMBER_NOTE {
        bigint note_id PK
        bigint member_id FK
        text body
        timestamptz created_at
        text created_by
    }
    PLAN {
        bigint plan_id PK
        text name UK
        text billing_basis
        integer pack_size
        boolean is_active
    }
    PLAN_PRICE {
        bigint plan_price_id PK
        bigint plan_id FK
        numeric amount_ghs
        timestamptz valid_from
        timestamptz valid_to
    }
    MEMBER_PLAN {
        bigint member_plan_id PK
        bigint member_id FK
        bigint plan_id FK
        timestamptz valid_from
        timestamptz valid_to
        text effective_changed_by
    }
    TRAINER {
        bigint trainer_id PK
        text name
        boolean is_active
    }
    CLASS_TYPE {
        bigint class_type_id PK
        text name UK
        boolean is_active
    }
    CLASS_SESSION {
        bigint session_id PK
        bigint class_type_id FK
        bigint trainer_id FK
        timestamptz starts_at
        integer capacity
        text delivery_mode
        text join_url
    }
    BOOKING {
        bigint booking_id PK
        bigint member_id FK
        bigint session_id FK
        timestamptz booked_at
        text status
    }
    AUDIT_LOG {
        bigint audit_id PK
        text entity_type
        bigint record_id
        text operation
        timestamptz changed_at
        text changed_by
        jsonb old_values
        jsonb new_values
    }

    MEMBER ||--o{ MEMBER_NOTE : has
    MEMBER ||--o{ MEMBER_PLAN : holds
    PLAN ||--o{ MEMBER_PLAN : defines
    PLAN ||--o{ PLAN_PRICE : has
    CLASS_TYPE ||--o{ CLASS_SESSION : describes
    TRAINER ||--o{ CLASS_SESSION : leads
    MEMBER ||--o{ BOOKING : makes
    CLASS_SESSION ||--o{ BOOKING : receives
```

## Integrity rules

- Trim and lowercase emails; enforce uniqueness.
- Use nonoverlapping `[valid_from, valid_to)` periods per member or plan; require end > start.
- Begin membership periods at or after `plan_history_known_from`; require evidence to backdate coverage.
- Treat unknown price starts as unbounded for overlap checks only.
- Require positive capacity; count only `CONFIRMED` bookings.
- Enforce unique `(member_id, session_id)` across both statuses; reinstate cancelled rows on rebooking.
- Keep booking member and original `booked_at` fixed; audit session moves and reject destination conflicts.
- Require join URLs for virtual sessions; prohibit them for in-person sessions.
- Use `is_active` to control future selection.

### Nullability

All fields are required; text must be nonblank. Exceptions:

| Field | Null allowed when |
|---|---|
| `Member.phone` | Unavailable. |
| `Member.plan_history_known_from` | Coverage unknown. |
| `MemberNote.created_at`, `created_by` | Missing from imports. |
| `Plan.pack_size` | Non-pack plan; otherwise positive. |
| `MemberPlan.valid_to`, `PlanPrice.valid_to` | Open-ended. |
| `MemberPlan.effective_changed_by` | Missing source actor. |
| `PlanPrice.valid_from` | Missing source date. |
| `ClassSession.join_url` | In-person session. |
| `Booking.booked_at` | Missing source timestamp. |
| `AuditLog.old_values`, `new_values` | Old on insert; new on delete. |

### Capacity

- Coordinate bookings, reinstatements, moves, and capacity changes through one database protocol.
- Make moves atomic; failures preserve the original reservation.
- Specify locking, isolation, and snapshot freshness during physical design.
- Test concurrent last-place requests and insertion versus capacity reduction.

### Audit

- Trigger audits for bookings, memberships, coverage boundaries, prices, notes, and sessions.
- Commit changes and audit entries together.
- Keep audit entries append-only, without source foreign keys.
- Set actor from transaction-scoped staff context; fall back to database login.
- Preserve source membership actors in `effective_changed_by`; record importer attribution separately.

### Retention

- Deactivate referenced members, trainers, and class types; delete only when unused.
- Retire plans; retain membership and price history.
- Delete sessions only without bookings; cancel bookings.
- Retain edited or deleted notes in audit snapshots.
- Restrict foreign-key deletions.

## Reports

- Timezone: `Africa/Accra`.
- Reference date: **2025-02-28**.
- Membership lookup: before or without coverage → **unknown history**; within coverage → matching plan or **no active plan**.

| Report | Definition |
|---|---|
| February occupancy | Sessions in `[2025-02-01, 2025-03-01)`: current confirmed bookings / current capacity × 100. Include empty sessions and evaluation time. |
| Trainer ranking | Confirmed bookings for February sessions; include zero totals and tie equal totals. |
| Inactive members | No confirmed booking for sessions in `[2025-01-30, 2025-03-01)`; include never-booked members. |
| Kwame's history | Bookings plus audit snapshots in `audit_id` order per booking, including prior sessions and status changes. Label imports; apply membership coverage at original `booked_at`, or return unknown when missing. |
| Plan on a date | Membership lookup at Accra midnight. |

- Use consistent statement snapshots.
- Treat bookings as a proxy for attendance.
- Retrieve earlier session details from session records and audit snapshots.

## Ambiguity log

| Issue | Decision / reason |
|---|---|
| Repeated class details | Separate class types and sessions; occurrences have independent trainers, capacities, and times. |
| Free-form notes | Separate MemberNote entries; PostgreSQL text supports them without another database. |
| Membership eligibility | Allow gaps and bookings without a plan; eligibility is unspecified. |
| Multiple plans | Allow one effective plan per member; derive current plan from periods. |
| Business history and audit | Periods establish effective values; audit records establish changes and actors. |
| Billing | Nonnegative GHS amounts, two decimal places. Bases: `MONTHLY`, `PER_CLASS`, `CLASS_PACK`; supplied pack size: 10. |
| Entitlements | Limits, expiry, credits, payments, and charging policy remain outside scope. |
| Virtual delivery | Share the session model; exclude hybrid delivery. |
| Rooms and scheduling clashes | Treat rubric references as examples, not requirements. |
| Source session identity | Group imports by class name, trainer, and timestamp. |
| Duplicate bookings 6 and 95 | Match normalized member and session; retain 6. |
| Strength, 7 February, 12:00: 9 bookings / 8 places | Provisionally retain 86–93; import 94 (Esi Quaye) as cancelled. Use IDs as assumed first-come order, not proven chronology. |
| Reconciliation | Treat source reservations as confirmed; reconcile before insertion. Preserve CSVs and this decision; audit actual imported states. |
| Missing booking times | Import null; report unknown original plan-at-booking. |
| Missing note metadata | Preserve nulls; audit import separately. |
| Date-only plan changes | Apply at Accra midnight; preserve source actor on the new-plan period. |
| Incomplete membership history | Provisionally assume completeness from each member's earliest change; begin coverage and new-plan period there. |
| Members without changes | Provisionally assume snapshot at 28 February 2025, 00:00 Accra; begin coverage and exported plan there. |
| Yaa on 1 February | Unknown history; MONTHLY is suggested by the source but coverage is unverified. |
| Undated prices | Preserve unknown starts; historical applicability remains unknown. |
| Missing zero-activity examples | Add labelled synthetic members and sessions to seed data. |
| Shared database logins | Fallback attribution identifies the account, not individual staff. |
| Note deletion | Audit retains previous text. |
| Descriptive names | Keep stable IDs; full historical label reconstruction is outside scope. |

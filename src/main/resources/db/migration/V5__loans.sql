-- V5: loan

-- Rows without an institution are the organization's templates, copied into each new institution.
CREATE TABLE visitor_role (
    id                       BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    created_at               TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at               TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version                  BIGINT       NOT NULL DEFAULT 0,
    organization_id          BIGINT       NOT NULL REFERENCES organization (id),
    institution_id           BIGINT,
    name                     VARCHAR(255) NOT NULL,
    requires_grade           BOOLEAN      NOT NULL DEFAULT FALSE,
    max_days                 INTEGER      NOT NULL,
    max_active_loans         INTEGER      NOT NULL DEFAULT 5,
    overdue_block_threshold  INTEGER      NOT NULL DEFAULT 1,
    grace_days               INTEGER      NOT NULL DEFAULT 0,
    CONSTRAINT fk_visitor_role_institution_organization
        FOREIGN KEY (organization_id, institution_id)
        REFERENCES institution (organization_id, id),
    CONSTRAINT uq_visitor_role_institution_id UNIQUE (institution_id, id),
    CONSTRAINT ck_visitor_role_max_days_positive CHECK (max_days > 0),
    CONSTRAINT ck_visitor_role_max_active_loans_positive CHECK (max_active_loans > 0),
    CONSTRAINT ck_visitor_role_overdue_block_threshold_positive CHECK (overdue_block_threshold > 0),
    CONSTRAINT ck_visitor_role_grace_days_not_negative CHECK (grace_days >= 0)
);

CREATE UNIQUE INDEX uq_visitor_role_scope_name_lower
    ON visitor_role (organization_id, institution_id, LOWER(name)) NULLS NOT DISTINCT;

CREATE TABLE school_grade (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    organization_id  BIGINT       NOT NULL REFERENCES organization (id),
    institution_id   BIGINT,
    level            VARCHAR(50)  NOT NULL,
    grade            INTEGER      NOT NULL,
    CONSTRAINT fk_school_grade_institution_organization
        FOREIGN KEY (organization_id, institution_id)
        REFERENCES institution (organization_id, id),
    CONSTRAINT uq_school_grade_institution_id UNIQUE (institution_id, id),
    CONSTRAINT uq_school_grade_scope_level_grade
        UNIQUE NULLS NOT DISTINCT (organization_id, institution_id, level, grade),
    CONSTRAINT ck_school_grade_level CHECK (level IN ('PRIMARY', 'SECONDARY')),
    CONSTRAINT ck_school_grade_range CHECK (
        (level = 'PRIMARY'   AND grade BETWEEN 1 AND 6)
     OR (level = 'SECONDARY' AND grade BETWEEN 1 AND 5))
);

-- The composite keys keep a visitor's role and grade inside the visitor's institution.
CREATE TABLE visitor (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version         BIGINT       NOT NULL DEFAULT 0,
    institution_id  BIGINT       NOT NULL REFERENCES institution (id),
    name            VARCHAR(255) NOT NULL,
    role_id         BIGINT       NOT NULL,
    grade_id        BIGINT,
    active          BOOLEAN      NOT NULL DEFAULT TRUE,
    CONSTRAINT fk_visitor_role FOREIGN KEY (institution_id, role_id)
        REFERENCES visitor_role (institution_id, id),
    CONSTRAINT fk_visitor_grade FOREIGN KEY (institution_id, grade_id)
        REFERENCES school_grade (institution_id, id),
    CONSTRAINT uq_visitor_institution_id UNIQUE (institution_id, id)
);

CREATE INDEX idx_visitor_institution ON visitor (institution_id);
CREATE INDEX idx_visitor_role  ON visitor (role_id);
CREATE INDEX idx_visitor_grade ON visitor (grade_id);
CREATE UNIQUE INDEX uq_visitor_grade_name_lower
    ON visitor (institution_id, grade_id, LOWER(name)) NULLS NOT DISTINCT
    WHERE active;

CREATE TABLE loan_movement (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    version      BIGINT      NOT NULL DEFAULT 0,
    library_id   BIGINT      NOT NULL REFERENCES library (id),
    loaned_by_id BIGINT      NOT NULL REFERENCES account (id),
    loaned_to_id BIGINT      NOT NULL REFERENCES visitor (id),
    expires_by   TIMESTAMPTZ NOT NULL,
    notes        TEXT,
    CONSTRAINT ck_loan_movement_expires_after_creation CHECK (expires_by > created_at)
);

CREATE INDEX idx_loan_movement_library_date ON loan_movement (library_id, created_at DESC);
CREATE INDEX idx_loan_movement_loaned_to    ON loan_movement (loaned_to_id);
CREATE INDEX idx_loan_movement_loaned_by    ON loan_movement (loaned_by_id);

CREATE TABLE loan_movement_line (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    version          BIGINT      NOT NULL DEFAULT 0,
    loan_movement_id BIGINT      NOT NULL REFERENCES loan_movement (id),
    copy_id          BIGINT      NOT NULL REFERENCES copy (id),
    resolved_at      TIMESTAMPTZ,
    resolved_by_id   BIGINT      REFERENCES account (id),
    outcome          VARCHAR(50),
    -- Calendar days past the due date in the institution's time zone
    days_late        INTEGER,
    CONSTRAINT uq_loan_movement_line UNIQUE (loan_movement_id, copy_id),
    CONSTRAINT ck_loan_line_outcome
        CHECK (outcome IN ('RETURNED', 'RETURNED_DAMAGED', 'LOST', 'DISCARDED')),
    CONSTRAINT ck_loan_line_days_late_not_negative CHECK (days_late >= 0),
    CONSTRAINT ck_loan_line_resolution_complete CHECK (
        (resolved_at IS NULL AND resolved_by_id IS NULL AND outcome IS NULL AND days_late IS NULL)
     OR (resolved_at IS NOT NULL AND resolved_by_id IS NOT NULL AND outcome IS NOT NULL
         AND days_late IS NOT NULL))
);

CREATE UNIQUE INDEX uq_loan_line_open_copy
    ON loan_movement_line (copy_id)
    WHERE resolved_at IS NULL;
CREATE INDEX idx_loan_line_copy        ON loan_movement_line (copy_id);
CREATE INDEX idx_loan_line_resolved_by ON loan_movement_line (resolved_by_id);

ALTER TABLE stock_movement_line
    ADD CONSTRAINT fk_stock_movement_line_loan_line
    FOREIGN KEY (loan_line_id) REFERENCES loan_movement_line (id);

-- Infractions outside the loan outcomes, weighed on the visitor's reputation
CREATE TABLE visitor_incident_type (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version         BIGINT       NOT NULL DEFAULT 0,
    institution_id  BIGINT       NOT NULL REFERENCES institution (id),
    name            VARCHAR(255) NOT NULL,
    weight          INTEGER      NOT NULL,
    serious         BOOLEAN      NOT NULL DEFAULT FALSE,
    active          BOOLEAN      NOT NULL DEFAULT TRUE,
    CONSTRAINT uq_visitor_incident_type_institution_id UNIQUE (institution_id, id),
    CONSTRAINT ck_visitor_incident_type_weight_positive CHECK (weight > 0)
);

CREATE UNIQUE INDEX uq_visitor_incident_type_name_lower
    ON visitor_incident_type (institution_id, LOWER(name));

CREATE TABLE visitor_incident (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    institution_id  BIGINT      NOT NULL,
    visitor_id      BIGINT      NOT NULL,
    type_id         BIGINT      NOT NULL,
    loan_line_id    BIGINT      REFERENCES loan_movement_line (id),
    -- The loan's library, or where it was recorded; NULL counts for the whole institution
    library_id      BIGINT,
    recorded_by_id  BIGINT      NOT NULL REFERENCES account (id),
    notes           TEXT,
    CONSTRAINT fk_visitor_incident_visitor FOREIGN KEY (institution_id, visitor_id)
        REFERENCES visitor (institution_id, id),
    CONSTRAINT fk_visitor_incident_type FOREIGN KEY (institution_id, type_id)
        REFERENCES visitor_incident_type (institution_id, id),
    CONSTRAINT fk_visitor_incident_library FOREIGN KEY (institution_id, library_id)
        REFERENCES library (institution_id, id)
);

CREATE INDEX idx_visitor_incident_visitor_date ON visitor_incident (visitor_id, created_at DESC);
CREATE INDEX idx_visitor_incident_type        ON visitor_incident (type_id);
CREATE INDEX idx_visitor_incident_loan_line   ON visitor_incident (loan_line_id);
CREATE INDEX idx_visitor_incident_library     ON visitor_incident (library_id);
CREATE INDEX idx_visitor_incident_recorded_by ON visitor_incident (recorded_by_id);

-- Reputation history of the last 12 months by visitor and library. Each loan line falls in one
-- category; a recovered loss counts as late. Incidents without a library have a NULL library_id.
-- A UNION ALL rather than a join so that filters on visitor or institution reach the base tables.
CREATE VIEW visitor_history_by_library AS
SELECT visitor_id,
       institution_id,
       library_id,
       SUM(resolved)::bigint          AS resolved,
       SUM(late)::bigint              AS late,
       SUM(damaged)::bigint           AS damaged,
       SUM(lost)::bigint              AS lost,
       SUM(incident_points)::bigint   AS incident_points,
       SUM(serious_incidents)::bigint AS serious_incidents
FROM (
    SELECT m.loaned_to_id AS visitor_id,
           v.institution_id,
           m.library_id,
           1 AS resolved,
           ((l.outcome = 'RETURNED' AND l.days_late > r.grace_days)
             OR (l.outcome = 'LOST' AND rec.id IS NOT NULL))::int AS late,
           (l.outcome IN ('RETURNED_DAMAGED', 'DISCARDED'))::int AS damaged,
           (l.outcome = 'LOST' AND rec.id IS NULL)::int AS lost,
           0 AS incident_points,
           0 AS serious_incidents
    FROM loan_movement_line l
    JOIN loan_movement m ON m.id = l.loan_movement_id
    JOIN visitor v ON v.id = m.loaned_to_id
    JOIN visitor_role r ON r.id = v.role_id
    LEFT JOIN stock_movement_line ex ON ex.loan_line_id = l.id
    LEFT JOIN stock_movement_line rec ON rec.recovered_line_id = ex.id
    WHERE l.resolved_at >= now() - interval '12 months'
    UNION ALL
    SELECT i.visitor_id, i.institution_id, i.library_id, 0, 0, 0, 0, t.weight, t.serious::int
    FROM visitor_incident i
    JOIN visitor_incident_type t ON t.id = i.type_id
    WHERE i.created_at >= now() - interval '12 months'
) h
GROUP BY visitor_id, institution_id, library_id;

-- Overdue once past the due date, like the loan listing; blocking once the role's grace days
-- have passed too, which is what stops new loans
CREATE VIEW visitor_open_loans_by_library AS
SELECT m.loaned_to_id AS visitor_id,
       v.institution_id,
       m.library_id,
       COUNT(*) AS open,
       COUNT(*) FILTER (WHERE m.expires_by < now()) AS overdue,
       COUNT(*) FILTER (WHERE m.expires_by < now() - r.grace_days * interval '24 hours') AS blocking
FROM loan_movement_line l
JOIN loan_movement m ON m.id = l.loan_movement_id
JOIN visitor v ON v.id = m.loaned_to_id
JOIN visitor_role r ON r.id = v.role_id
WHERE l.resolved_at IS NULL
GROUP BY m.loaned_to_id, v.institution_id, m.library_id;

-- One row per visitor, across the institution's libraries. Same reputation rules as NativeLMS,
-- except that discarded copies weigh as damaged and incidents add their type's weight, counting
-- as serious like a loss when their type says so. Joining on the institution too lets a filter
-- on it reach the aggregated views.
CREATE VIEW visitor_stats AS
SELECT v.id AS visitor_id,
       v.institution_id,
       (CASE
            WHEN COALESCE(h.lost + h.serious_incidents, 0) >= 3
              OR (COALESCE(h.lost + h.serious_incidents, 0) >= 2
                  AND (h.late + h.damaged * 2 + h.lost * 4 + h.incident_points)::numeric
                      / NULLIF(h.resolved, 0) >= 1.5) THEN 'AT_RISK'
            WHEN COALESCE(h.resolved, 0) < 3 THEN 'NEW'
            WHEN (h.late + h.damaged * 2 + h.lost * 4 + h.incident_points)::numeric
                 / h.resolved >= 0.5 THEN 'REGULAR'
            ELSE 'RELIABLE'
        END)::varchar(50) AS reputation,
       COALESCE(h.incident_points, 0)::bigint AS incident_points,
       COALESCE(o.overdue, 0)::bigint AS overdue_loans
FROM visitor v
LEFT JOIN (
    SELECT visitor_id, institution_id,
           SUM(resolved) AS resolved, SUM(late) AS late, SUM(damaged) AS damaged,
           SUM(lost) AS lost, SUM(incident_points) AS incident_points,
           SUM(serious_incidents) AS serious_incidents
    FROM visitor_history_by_library
    GROUP BY visitor_id, institution_id
) h ON h.visitor_id = v.id AND h.institution_id = v.institution_id
LEFT JOIN (
    SELECT visitor_id, institution_id, SUM(overdue) AS overdue
    FROM visitor_open_loans_by_library
    GROUP BY visitor_id, institution_id
) o ON o.visitor_id = v.id AND o.institution_id = v.institution_id;

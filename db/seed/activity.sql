-- Test activity on top of catalog.sql: visitors, loans in every state (open, overdue, partly
-- returned, returned on time and late, damaged, lost and discarded), visitors with loans in two
-- libraries, incidents that put one visitor at risk, damaged copies still on the shelves and
-- labels left outdated by catalog changes. Around those stories, the rest of the school borrows
-- on every school day of the last four months and a few copies leave the stock, so the activity
-- charts have history. Dates count back from the day it runs. Runs once; a second run does
-- nothing.
--
--   docker compose exec -T db sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < db/seed/activity.sql

-- Same as in catalog.sql: lines joined with " / ", parts without a value skipped
CREATE FUNCTION pg_temp.label_text(p_layout JSONB, p_parts JSONB, p_copy TEXT)
RETURNS TEXT LANGUAGE sql AS $$
  SELECT string_agg(text, ' / ' ORDER BY n)
  FROM (SELECT l.n, string_agg(coalesce(r.rule ->> 'prefix', '') || v.value,
                               coalesce(l.line ->> 'separator', '') ORDER BY r.n) AS text
        FROM jsonb_array_elements(p_layout -> 'lines') WITH ORDINALITY AS l (line, n)
        CROSS JOIN LATERAL jsonb_array_elements(l.line -> 'parts') WITH ORDINALITY AS r (rule, n)
        CROSS JOIN LATERAL (SELECT CASE r.rule ->> 'part' WHEN 'COPY_NUMBER' THEN p_copy
                                   ELSE p_parts -> (r.rule ->> 'part') ->> 'value' END) AS v (value)
        WHERE v.value IS NOT NULL
        GROUP BY l.n, l.line) AS lines;
$$;

-- Same as in catalog.sql: a weekday p_days_ago back, at a school hour the salt picks
CREATE FUNCTION pg_temp.school_time(p_zone TEXT, p_days_ago INT, p_salt TEXT)
RETURNS TIMESTAMPTZ LANGUAGE sql AS $$
  SELECT ((d - CASE extract(isodow FROM d) WHEN 6 THEN 1 WHEN 7 THEN 2 ELSE 0 END)
          + TIME '08:00' + make_interval(mins => abs(hashtext(p_salt)) % 420)) AT TIME ZONE p_zone
  FROM (SELECT (now() AT TIME ZONE p_zone)::DATE - p_days_ago AS d) AS x;
$$;

-- A loan as LoanService makes it at p_at: due at the end of the role's last day in the
-- institution's time zone, with copies the library already had, undamaged, and that no loan or
-- damage touched since. The check is stricter than needed, so loans can be added in any order.
CREATE FUNCTION pg_temp.lend_at(p_library BIGINT, p_visitor TEXT, p_by BIGINT, p_copies INT,
                                p_at TIMESTAMPTZ)
RETURNS BIGINT LANGUAGE plpgsql AS $$
DECLARE
  v_at   TIMESTAMPTZ := p_at;
  v_loan BIGINT;
  v_lent INT;
BEGIN
  INSERT INTO loan_movement (library_id, loaned_by_id, loaned_to_id, expires_by, created_at,
                             updated_at)
  SELECT l.id, p_by, v.id,
         ((v_at AT TIME ZONE i.time_zone)::DATE + r.max_days + 1)::TIMESTAMP AT TIME ZONE i.time_zone
           - INTERVAL '1 microsecond',
         v_at, v_at
  FROM library l
  JOIN institution i ON i.id = l.institution_id
  JOIN visitor v ON v.institution_id = i.id AND v.name = p_visitor
  JOIN visitor_role r ON r.id = v.role_id
  WHERE l.id = p_library
  RETURNING id INTO v_loan;

  INSERT INTO loan_movement_line (loan_movement_id, copy_id, created_at, updated_at)
  SELECT v_loan, c.id, v_at, v_at
  FROM copy c
  WHERE c.library_id = p_library AND c.status = 'AVAILABLE' AND c.damaged_at IS NULL
    AND c.created_at <= v_at
    AND NOT EXISTS (SELECT 1 FROM loan_movement_line ll
                    WHERE ll.copy_id = c.id AND coalesce(ll.resolved_at, 'infinity') > v_at)
    AND NOT EXISTS (SELECT 1 FROM copy_condition_event e
                    WHERE e.copy_id = c.id AND e.created_at > v_at)
  ORDER BY md5(c.id || p_visitor || v_at)
  LIMIT p_copies;
  GET DIAGNOSTICS v_lent = ROW_COUNT;
  IF v_lent < p_copies THEN
    RAISE EXCEPTION 'Library % has no % copies to lend', p_library, p_copies;
  END IF;

  UPDATE copy SET status = 'ON_LOAN'
  WHERE id IN (SELECT copy_id FROM loan_movement_line WHERE loan_movement_id = v_loan);
  RETURN v_loan;
END $$;

CREATE FUNCTION pg_temp.lend(p_library BIGINT, p_visitor TEXT, p_by BIGINT, p_copies INT,
                             p_days_ago INT)
RETURNS BIGINT LANGUAGE sql AS $$
  SELECT pg_temp.lend_at(p_library, p_visitor, p_by, p_copies,
                         now() - make_interval(days => p_days_ago));
$$;

CREATE FUNCTION pg_temp.damage_at(p_copy BIGINT, p_by BIGINT, p_reason TEXT, p_at TIMESTAMPTZ)
RETURNS VOID LANGUAGE sql AS $$
  UPDATE copy SET damaged_at = p_at, damaged_by_id = p_by WHERE id = p_copy;
  INSERT INTO copy_condition_event (copy_id, type, actor_id, reason, created_at)
    VALUES (p_copy, 'DAMAGED', p_by, p_reason, p_at);
$$;

CREATE FUNCTION pg_temp.damage(p_copy BIGINT, p_by BIGINT, p_reason TEXT, p_days_ago INT)
RETURNS VOID LANGUAGE sql AS $$
  SELECT pg_temp.damage_at(p_copy, p_by, p_reason, now() - make_interval(days => p_days_ago));
$$;

-- Resolves the loan's lines in order as LoanResolutionService does, at p_at; a null outcome
-- leaves the line open. Lost and discarded copies leave the stock through an exit.
CREATE FUNCTION pg_temp.settle_at(p_loan BIGINT, p_outcomes TEXT[], p_at TIMESTAMPTZ,
                                  p_by BIGINT)
RETURNS VOID LANGUAGE plpgsql AS $$
DECLARE
  v_at   TIMESTAMPTZ := p_at;
  v_line RECORD;
  v_exit BIGINT;
BEGIN
  FOR v_line IN
    SELECT ll.id, ll.copy_id, m.library_id, o.outcome,
           greatest(0, (v_at AT TIME ZONE i.time_zone)::DATE
                       - (m.expires_by AT TIME ZONE i.time_zone)::DATE) AS days_late
    FROM (SELECT id, copy_id, loan_movement_id, row_number() OVER (ORDER BY id) AS n
          FROM loan_movement_line WHERE loan_movement_id = p_loan) AS ll
    JOIN unnest(p_outcomes) WITH ORDINALITY AS o (outcome, n) ON o.n = ll.n
    JOIN loan_movement m ON m.id = ll.loan_movement_id
    JOIN library l ON l.id = m.library_id
    JOIN institution i ON i.id = l.institution_id
    WHERE o.outcome IS NOT NULL
  LOOP
    UPDATE loan_movement_line
    SET resolved_at = v_at, resolved_by_id = p_by, outcome = v_line.outcome,
        days_late = v_line.days_late, updated_at = v_at
    WHERE id = v_line.id;
    UPDATE copy SET status = CASE WHEN v_line.outcome IN ('LOST', 'DISCARDED') THEN v_line.outcome
                                  ELSE 'AVAILABLE' END
    WHERE id = v_line.copy_id;

    IF v_line.outcome = 'RETURNED_DAMAGED' THEN
      PERFORM pg_temp.damage_at(v_line.copy_id, p_by, 'Devuelto con daños', v_at);
    ELSIF v_line.outcome IN ('LOST', 'DISCARDED') THEN
      INSERT INTO stock_movement (library_id, type, reason, signed_by_id, created_at)
        VALUES (v_line.library_id, 'EXIT',
                CASE v_line.outcome WHEN 'LOST' THEN 'LOSS' ELSE 'DAMAGE' END, p_by, v_at)
        RETURNING id INTO v_exit;
      INSERT INTO stock_movement_line (movement_id, copy_id, loan_line_id, created_at)
        VALUES (v_exit, v_line.copy_id, v_line.id, v_at);
    END IF;
  END LOOP;
END $$;

CREATE FUNCTION pg_temp.settle(p_loan BIGINT, p_outcomes TEXT[], p_days_ago INT, p_by BIGINT)
RETURNS VOID LANGUAGE sql AS $$
  SELECT pg_temp.settle_at(p_loan, p_outcomes, now() - make_interval(days => p_days_ago), p_by);
$$;

-- The automatic update LabelService makes when a book's data changes: patterns where the part is
-- derived take the new value, and the copies keep the label stuck on them, now outdated
CREATE FUNCTION pg_temp.follow(p_book BIGINT, p_part TEXT, p_value TEXT, p_by BIGINT,
                               p_days_ago INT)
RETURNS VOID LANGUAGE sql AS $$
  WITH changed AS (
    UPDATE book_label
    SET parts = jsonb_set(parts, ARRAY[p_part, 'value'], to_jsonb(p_value)),
        code = pg_temp.label_text(layout, jsonb_set(parts, ARRAY[p_part, 'value'], to_jsonb(p_value)),
                                  NULL),
        text_template = pg_temp.label_text(layout, jsonb_set(parts, ARRAY[p_part, 'value'], to_jsonb(p_value)),
                                           E'\x1F'),
        revision = revision + 1,
        updated_at = now() - make_interval(days => p_days_ago)
    WHERE book_id = p_book AND parts -> p_part ->> 'origin' = 'DERIVED'
    RETURNING id, revision, scheme_id, parts, code)
  INSERT INTO book_label_revision (book_label_id, revision_number, scheme_id, parts, code,
                                   changed_by_id, change_reason, created_at)
  SELECT id, revision, scheme_id, parts, code, p_by, 'Updated automatically',
         now() - make_interval(days => p_days_ago)
  FROM changed;
$$;

DO $$
DECLARE
  v_org      BIGINT;
  v_owner    BIGINT;
  v_inst1    BIGINT;
  v_inst2    BIGINT;
  v_prim     BIGINT;
  v_sec      BIGINT;
  v_cen      BIGINT;
  v_sm_lib   BIGINT;
  v_sm_staff BIGINT;
  v_sr_lib   BIGINT;
  v_sr_staff BIGINT;
  v_book     BIGINT;
  v_copy     BIGINT;
  v_loan     BIGINT;
  v_lib      BIGINT;
  v_by       BIGINT;
  v_inst     BIGINT;
  v_staff    BIGINT;
  v_zone     TEXT;
  v_level    TEXT;
  v_story    TEXT[];
  v_day      INT;
  v_date     DATE;
  v_at       TIMESTAMPTZ;
  v_visitor  TEXT;
  v_max_days INT;
  v_copies   INT;
  v_line     BIGINT;
  v_n        INT;
  v_roll     FLOAT;
  v_outcome  TEXT;
  v_after    INT;
  v_back     DATE;
  v_back_at  TIMESTAMPTZ;
  v_outcomes TEXT[];
  v_days     INT;
  v_reason   TEXT;
  v_movement BIGINT;
BEGIN
  SELECT organization_id, id INTO v_org, v_owner FROM account WHERE role = 'OWNER' ORDER BY id LIMIT 1;
  SELECT id INTO v_inst1 FROM institution WHERE organization_id = v_org AND name = 'Colegio San Martín';
  SELECT id INTO v_inst2 FROM institution WHERE organization_id = v_org AND name = 'Colegio Santa Rosa';
  IF v_inst1 IS NULL OR v_inst2 IS NULL THEN
    RAISE EXCEPTION 'Run catalog.sql first';
  END IF;
  IF EXISTS (SELECT 1 FROM visitor WHERE institution_id IN (v_inst1, v_inst2)) THEN
    RAISE NOTICE 'Already seeded';
    RETURN;
  END IF;

  SELECT id INTO v_prim FROM library WHERE institution_id = v_inst1 AND name = 'Biblioteca Primaria';
  SELECT id INTO v_sec FROM library WHERE institution_id = v_inst1 AND name = 'Biblioteca Secundaria';
  SELECT id INTO v_cen FROM library WHERE institution_id = v_inst2 AND name = 'Biblioteca Central';
  SELECT id INTO v_sm_lib FROM account WHERE username = 'sanmartin.bibliotecario';
  SELECT id INTO v_sm_staff FROM account WHERE username = 'sanmartin.staff';
  SELECT id INTO v_sr_lib FROM account WHERE username = 'santarosa.bibliotecario';
  SELECT id INTO v_sr_staff FROM account WHERE username = 'santarosa.staff';

  -- The inactive visitors left with every loan returned, as deactivation requires
  INSERT INTO visitor (institution_id, name, role_id, grade_id, active)
  SELECT i.id, v.name, r.id, g.id, v.active
  FROM (VALUES
    (v_inst1, 'Lucía Quispe', 'Student', 'PRIMARY', 3, TRUE),
    (v_inst1, 'Mateo Huamán', 'Student', 'PRIMARY', 4, TRUE),
    (v_inst1, 'Valentina Rojas', 'Student', 'PRIMARY', 5, TRUE),
    (v_inst1, 'Diego Flores', 'Student', 'PRIMARY', 6, TRUE),
    (v_inst1, 'Camila Torres', 'Student', 'SECONDARY', 1, TRUE),
    (v_inst1, 'Sebastián Mendoza', 'Student', 'SECONDARY', 2, TRUE),
    (v_inst1, 'Isabella Castillo', 'Student', 'SECONDARY', 3, TRUE),
    (v_inst1, 'Joaquín Vargas', 'Student', 'SECONDARY', 5, FALSE),
    (v_inst1, 'Carmen Salazar', 'Teacher', NULL, NULL, TRUE),
    (v_inst1, 'Jorge Paredes', 'Teacher', NULL, NULL, TRUE),
    (v_inst2, 'Sofía Ramírez', 'Student', 'PRIMARY', 2, TRUE),
    (v_inst2, 'Thiago Gutiérrez', 'Student', 'PRIMARY', 5, TRUE),
    (v_inst2, 'Renata Chávez', 'Student', 'SECONDARY', 1, TRUE),
    (v_inst2, 'Gael Navarro', 'Student', 'SECONDARY', 4, TRUE),
    (v_inst2, 'Elena Cáceres', 'Teacher', NULL, NULL, TRUE),
    (v_inst2, 'Luis Herrera', 'Teacher', NULL, NULL, FALSE)
  ) AS v (institution_id, name, role, level, grade, active)
  JOIN institution i ON i.id = v.institution_id
  JOIN visitor_role r ON r.institution_id = i.id AND r.name = v.role
  LEFT JOIN school_grade g ON g.institution_id = i.id AND g.level = v.level AND g.grade = v.grade;

  -- The visitors above have a story of their own; the everyday lending below leaves them out
  SELECT array_agg(name) INTO v_story FROM visitor WHERE institution_id IN (v_inst1, v_inst2);

  -- The rest of the school: students spread over every grade and six teachers per school, two of
  -- the students already gone
  INSERT INTO visitor (institution_id, name, role_id, grade_id, active)
  SELECT x.institution_id, x.name, r.id, g.id, x.n NOT IN (17, 40)
  FROM (
    SELECT i.id AS institution_id, i.size, f.name || ' ' || s.name AS name,
           row_number() OVER (PARTITION BY i.id ORDER BY md5(i.id || f.name || s.name)) AS n
    FROM (VALUES (v_inst1, 56), (v_inst2, 36)) AS i (id, size)
    CROSS JOIN unnest(ARRAY['Adriana', 'Alejandro', 'Andrea', 'Ángel', 'Antonella', 'Benjamín',
                            'Bruno', 'Carla', 'Daniela', 'Emilia', 'Facundo', 'Fernanda',
                            'Gabriel', 'Ian', 'Jimena', 'Josué', 'Julieta', 'Kevin', 'Leonardo',
                            'Luana', 'Marcelo', 'María José', 'Martina', 'Nicolás', 'Paula',
                            'Rodrigo', 'Samuel', 'Santiago', 'Ximena', 'Zoe']) AS f (name)
    CROSS JOIN unnest(ARRAY['Aguilar', 'Benavides', 'Cárdenas', 'Cruz', 'Espinoza', 'García',
                            'Guerrero', 'Huaman', 'Llanos', 'Mamani', 'Medina', 'Morales',
                            'Ortiz', 'Pérez', 'Ramos', 'Ríos', 'Sánchez', 'Soto', 'Tello',
                            'Villanueva', 'Zapata']) AS s (name)
    WHERE f.name || ' ' || s.name <> ALL (v_story)
  ) AS x
  JOIN visitor_role r ON r.institution_id = x.institution_id
                     AND r.name = CASE WHEN x.n > x.size - 6 THEN 'Teacher' ELSE 'Student' END
  LEFT JOIN school_grade g
    ON g.institution_id = x.institution_id AND x.n <= x.size - 6
   AND g.level = CASE WHEN (x.n - 1) % 11 < 6 THEN 'PRIMARY' ELSE 'SECONDARY' END
   AND g.grade = CASE WHEN (x.n - 1) % 11 < 6 THEN (x.n - 1) % 11 + 1 ELSE (x.n - 1) % 11 - 5 END
  WHERE x.n <= x.size;

  -- Registered when the year started
  UPDATE visitor
  SET created_at = pg_temp.school_time('America/Lima', 158, name),
      updated_at = pg_temp.school_time('America/Lima', 158, name)
  WHERE institution_id IN (v_inst1, v_inst2);

  -- Loans oldest first in each library, so a copy is never in two at once. Students keep a copy
  -- 7 days and teachers 10; staff lends, a librarian resolves the lost and discarded ones.

  -- Biblioteca Primaria: Diego is blocked by an overdue loan in every library of the school, Mateo
  -- has one copy still out and Camila, a Secundaria student, also borrows here
  v_loan := pg_temp.lend(v_prim, 'Lucía Quispe', v_sm_staff, 3, 60);
  PERFORM pg_temp.settle(v_loan, '{RETURNED,RETURNED,RETURNED}', 56, v_sm_staff);
  v_loan := pg_temp.lend(v_prim, 'Mateo Huamán', v_sm_staff, 2, 50);
  PERFORM pg_temp.settle(v_loan, '{RETURNED,RETURNED}', 40, v_sm_staff);
  v_loan := pg_temp.lend(v_prim, 'Valentina Rojas', v_sm_staff, 1, 45);
  PERFORM pg_temp.settle(v_loan, '{RETURNED_DAMAGED}', 41, v_sm_staff);
  v_loan := pg_temp.lend(v_prim, 'Diego Flores', v_sm_staff, 1, 40);
  PERFORM pg_temp.settle(v_loan, '{LOST}', 21, v_sm_lib);
  v_loan := pg_temp.lend(v_prim, 'Carmen Salazar', v_sm_lib, 3, 30);
  PERFORM pg_temp.settle(v_loan, '{RETURNED,RETURNED,DISCARDED}', 24, v_sm_lib);
  PERFORM pg_temp.lend(v_prim, 'Diego Flores', v_sm_staff, 2, 20);
  v_loan := pg_temp.lend(v_prim, 'Mateo Huamán', v_sm_staff, 2, 12);
  PERFORM pg_temp.settle(v_loan, '{RETURNED,NULL}', 6, v_sm_staff);
  PERFORM pg_temp.lend(v_prim, 'Lucía Quispe', v_sm_staff, 1, 3);
  PERFORM pg_temp.lend(v_prim, 'Camila Torres', v_sm_staff, 1, 2);
  PERFORM pg_temp.lend(v_prim, 'Valentina Rojas', v_sm_staff, 2, 1);
  PERFORM pg_temp.lend(v_prim, 'Carmen Salazar', v_sm_lib, 2, 0);

  -- Biblioteca Secundaria: Joaquín returned everything before leaving, Sebastián is overdue and
  -- Carmen, who teaches in Primaria, returned a copy late here
  v_loan := pg_temp.lend(v_sec, 'Isabella Castillo', v_sm_staff, 1, 70);
  PERFORM pg_temp.settle(v_loan, '{RETURNED}', 60, v_sm_staff);
  v_loan := pg_temp.lend(v_sec, 'Joaquín Vargas', v_sm_staff, 2, 65);
  PERFORM pg_temp.settle(v_loan, '{RETURNED,RETURNED}', 60, v_sm_staff);
  v_loan := pg_temp.lend(v_sec, 'Jorge Paredes', v_sm_lib, 2, 35);
  PERFORM pg_temp.settle(v_loan, '{RETURNED,RETURNED_DAMAGED}', 28, v_sm_staff);
  v_loan := pg_temp.lend(v_sec, 'Carmen Salazar', v_sm_lib, 1, 20);
  PERFORM pg_temp.settle(v_loan, '{RETURNED}', 8, v_sm_staff);
  PERFORM pg_temp.lend(v_sec, 'Sebastián Mendoza', v_sm_staff, 1, 15);
  PERFORM pg_temp.lend(v_sec, 'Camila Torres', v_sm_staff, 2, 4);
  PERFORM pg_temp.lend(v_sec, 'Jorge Paredes', v_sm_lib, 1, 2);
  PERFORM pg_temp.lend(v_sec, 'Isabella Castillo', v_sm_staff, 1, 0);

  -- Biblioteca Central: Renata lost one copy and destroyed another, Thiago is overdue
  v_loan := pg_temp.lend(v_cen, 'Luis Herrera', v_sr_lib, 2, 80);
  PERFORM pg_temp.settle(v_loan, '{RETURNED,RETURNED}', 72, v_sr_staff);
  v_loan := pg_temp.lend(v_cen, 'Renata Chávez', v_sr_staff, 1, 50);
  PERFORM pg_temp.settle(v_loan, '{LOST}', 30, v_sr_lib);
  v_loan := pg_temp.lend(v_cen, 'Elena Cáceres', v_sr_lib, 3, 40);
  PERFORM pg_temp.settle(v_loan, '{RETURNED_DAMAGED,RETURNED,RETURNED}', 33, v_sr_staff);
  v_loan := pg_temp.lend(v_cen, 'Gael Navarro', v_sr_staff, 1, 25);
  PERFORM pg_temp.settle(v_loan, '{RETURNED}', 16, v_sr_staff);
  PERFORM pg_temp.lend(v_cen, 'Thiago Gutiérrez', v_sr_staff, 2, 18);
  v_loan := pg_temp.lend(v_cen, 'Renata Chávez', v_sr_staff, 1, 9);
  PERFORM pg_temp.settle(v_loan, '{DISCARDED}', 2, v_sr_lib);
  v_loan := pg_temp.lend(v_cen, 'Gael Navarro', v_sr_staff, 2, 5);
  PERFORM pg_temp.settle(v_loan, '{RETURNED,NULL}', 1, v_sr_staff);
  PERFORM pg_temp.lend(v_cen, 'Sofía Ramírez', v_sr_staff, 1, 2);
  PERFORM pg_temp.lend(v_cen, 'Elena Cáceres', v_sr_lib, 2, 1);

  -- Incidents weigh on the reputation: Renata tore up the copy she discarded, a serious one that
  -- puts her at risk; Mateo's happened in Primaria and Isabella's was recorded for the whole school
  INSERT INTO visitor_incident_type (institution_id, name, weight, serious)
  SELECT i.id, t.name, t.weight, t.serious
  FROM (VALUES (v_inst1), (v_inst2)) AS i (id)
  CROSS JOIN (VALUES ('Mal comportamiento en sala', 1, FALSE),
                     ('Daño intencional al material', 3, TRUE)) AS t (name, weight, serious);

  INSERT INTO visitor_incident (institution_id, visitor_id, type_id, loan_line_id, library_id,
                                recorded_by_id, notes, created_at)
  SELECT v.institution_id, v.id, t.id, l.line_id, coalesce(l.library_id, x.library_id), x.by_id,
         x.notes, now() - make_interval(days => x.days_ago)
  FROM (VALUES ('Renata Chávez', 'Daño intencional al material', 'DISCARDED', NULL::BIGINT,
                v_sr_lib, 'Arrancó varias páginas', 2),
               ('Mateo Huamán', 'Mal comportamiento en sala', NULL, v_prim, v_sm_lib, NULL, 10),
               ('Isabella Castillo', 'Mal comportamiento en sala', NULL, NULL, v_sm_lib,
                'Reportado por la dirección', 6)
  ) AS x (visitor, type, outcome, library_id, by_id, notes, days_ago)
  JOIN visitor v ON v.institution_id IN (v_inst1, v_inst2) AND v.name = x.visitor
  JOIN visitor_incident_type t ON t.institution_id = v.institution_id AND t.name = x.type
  LEFT JOIN LATERAL (SELECT ll.id, m.library_id
                     FROM loan_movement_line ll
                     JOIN loan_movement m ON m.id = ll.loan_movement_id
                     WHERE m.loaned_to_id = v.id AND ll.outcome = x.outcome
                     LIMIT 1) AS l (line_id, library_id) ON TRUE;

  -- Damaged on the shelves, waiting for a librarian to repair or discard them, and one already
  -- repaired. Only copies never lent, so no loan happened while they were damaged.
  FOR v_lib, v_by IN VALUES (v_prim, v_sm_lib), (v_sec, v_sm_lib), (v_cen, v_sr_lib) LOOP
    PERFORM pg_temp.damage(c.id, v_by, d.reason, d.days_ago)
    FROM (SELECT id, row_number() OVER (ORDER BY md5(id::TEXT)) AS n
          FROM copy c
          WHERE library_id = v_lib AND status = 'AVAILABLE' AND damaged_at IS NULL
            AND NOT EXISTS (SELECT 1 FROM loan_movement_line WHERE copy_id = c.id)) AS c
    JOIN (VALUES (1, 'Tapa desprendida', 9), (2, 'Hojas rayadas con lapicero', 4),
                 (3, 'Lomo roto', 20)) AS d (n, reason, days_ago) USING (n);

    UPDATE copy SET damaged_at = NULL, damaged_by_id = NULL
    WHERE id = (SELECT copy_id FROM copy_condition_event e JOIN copy c ON c.id = e.copy_id
                WHERE c.library_id = v_lib AND e.reason = 'Lomo roto')
    RETURNING id INTO v_copy;
    INSERT INTO copy_condition_event (copy_id, type, actor_id, reason, created_at)
      VALUES (v_copy, 'REPAIRED', v_by, 'Lomo pegado', now() - INTERVAL '15 days');
  END LOOP;

  -- Copies that left the stock on their own, signed by the librarian: missing at an inventory
  -- count or too worn to keep. Only copies never lent nor damaged, so nothing touched them after.
  FOR v_lib, v_by, v_zone IN
    SELECT l.id, a.id, i.time_zone
    FROM library l
    JOIN institution i ON i.id = l.institution_id
    JOIN account a ON a.institution_id = i.id AND a.role = 'LIBRARIAN'
    WHERE l.id IN (v_prim, v_sec, v_cen)
  LOOP
    FOR v_n, v_days, v_reason IN
      VALUES (1, 98, 'LOSS'), (2, 64, 'DISCARD'), (3, 37, 'LOSS'), (4, 15, 'DISCARD'),
             (5, 6, 'DISCARD')
    LOOP
      v_at := pg_temp.school_time(v_zone, v_days, v_lib || ' exit ' || v_n);
      v_copy := NULL;
      SELECT id INTO v_copy FROM copy c
      WHERE library_id = v_lib AND status = 'AVAILABLE' AND damaged_at IS NULL
        AND created_at < v_at
        AND NOT EXISTS (SELECT 1 FROM loan_movement_line WHERE copy_id = c.id)
        AND NOT EXISTS (SELECT 1 FROM copy_condition_event WHERE copy_id = c.id)
      ORDER BY md5(id || ' exit')
      LIMIT 1;
      CONTINUE WHEN v_copy IS NULL;

      UPDATE copy SET status = CASE v_reason WHEN 'LOSS' THEN 'LOST' ELSE 'DISCARDED' END,
                      updated_at = v_at
      WHERE id = v_copy;
      INSERT INTO stock_movement (library_id, type, reason, signed_by_id, notes, created_at)
        VALUES (v_lib, 'EXIT', v_reason, v_by,
                CASE v_reason WHEN 'LOSS' THEN 'No se encontró en el inventario'
                              ELSE 'Muy deteriorado para seguir prestándose' END, v_at)
        RETURNING id INTO v_movement;
      INSERT INTO stock_movement_line (movement_id, copy_id, created_at)
        VALUES (v_movement, v_copy, v_at);
    END LOOP;
  END LOOP;

  -- Everyday lending over the last four months, oldest first so each loan finds the library as
  -- it was. On school days each library lends a few times, to visitors of its level who could
  -- borrow then: active, under the role's limit and with nothing overdue. Most copies come back
  -- on time, some late, a few damaged, lost or discarded; the ones due back after today are still
  -- out. Staff lends and receives, the librarian sometimes lends and resolves the losses.
  -- A day's loans of every library go in the order they happened, since teachers borrow in
  -- more than one library and the limits count them all.
  PERFORM setseed(0.42);
  FOR v_day IN REVERSE 120 .. 1 LOOP
    FOR v_lib, v_inst, v_zone, v_staff, v_by, v_level, v_at IN
      SELECT x.library_id, x.institution_id, x.time_zone, x.staff_id, x.librarian_id, x.level,
             (x.day + TIME '08:00' + make_interval(mins => floor(random() * 420)::INT))
               AT TIME ZONE x.time_zone AS at
      FROM (SELECT l.id AS library_id, i.id AS institution_id, i.time_zone, s.id AS staff_id,
                   a.id AS librarian_id, y.level, y.busy,
                   (now() AT TIME ZONE i.time_zone)::DATE - v_day AS day
            FROM (VALUES (v_prim, 'PRIMARY', 5), (v_sec, 'SECONDARY', 4), (v_cen, NULL, 4))
                 AS y (library_id, level, busy)
            JOIN library l ON l.id = y.library_id
            JOIN institution i ON i.id = l.institution_id
            JOIN account s ON s.institution_id = i.id AND s.role = 'STAFF'
            JOIN account a ON a.institution_id = i.id AND a.role = 'LIBRARIAN') AS x
      CROSS JOIN LATERAL generate_series(1, floor(random() * x.busy)::INT) AS g (n)
      WHERE extract(isodow FROM x.day) <= 5
      ORDER BY at
    LOOP
      v_date := (v_at AT TIME ZONE v_zone)::DATE;
      v_copies := CASE WHEN random() < 0.3 THEN 2 ELSE 1 END;

      -- Teachers have no grade and borrow in every library
      v_visitor := NULL;
      SELECT v.name, r.max_days INTO v_visitor, v_max_days
      FROM visitor v
      JOIN visitor_role r ON r.id = v.role_id
      LEFT JOIN school_grade g ON g.id = v.grade_id
      WHERE v.institution_id = v_inst AND v.active AND v.name <> ALL (v_story)
        AND (v_level IS NULL OR g.level IS NULL OR g.level = v_level)
        AND NOT EXISTS (
              SELECT 1 FROM loan_movement m
              JOIN loan_movement_line ll ON ll.loan_movement_id = m.id
              WHERE m.loaned_to_id = v.id AND m.created_at <= v_at AND m.expires_by < v_at
                AND coalesce(ll.resolved_at, 'infinity') > v_at)
        AND (SELECT count(*) FROM loan_movement m
             JOIN loan_movement_line ll ON ll.loan_movement_id = m.id
             WHERE m.loaned_to_id = v.id AND m.created_at <= v_at
               AND coalesce(ll.resolved_at, 'infinity') > v_at) + v_copies <= r.max_active_loans
      ORDER BY random()
      LIMIT 1;
      CONTINUE WHEN v_visitor IS NULL;

      BEGIN
        v_loan := pg_temp.lend_at(v_lib, v_visitor,
                                  CASE WHEN random() < 0.8 THEN v_staff ELSE v_by END,
                                  v_copies, v_at);
      EXCEPTION WHEN raise_exception THEN
        CONTINUE;
      END;

      v_n := 0;
      FOR v_line IN SELECT id FROM loan_movement_line WHERE loan_movement_id = v_loan ORDER BY id
      LOOP
        v_n := v_n + 1;
        v_roll := random();
        v_outcome := CASE WHEN v_roll < 0.025 THEN 'RETURNED_DAMAGED'
                          WHEN v_roll < 0.04 THEN 'LOST'
                          WHEN v_roll < 0.05 THEN 'DISCARDED'
                          ELSE 'RETURNED' END;
        v_after := CASE WHEN v_outcome = 'LOST' THEN v_max_days + 10 + floor(random() * 15)::INT
                        WHEN random() < 0.18 THEN v_max_days + 1 + floor(random() * 8)::INT
                        ELSE 1 + floor(random() * v_max_days)::INT END;
        v_back := v_date + v_after;
        v_back := v_back + CASE extract(isodow FROM v_back) WHEN 6 THEN 2 WHEN 7 THEN 1 ELSE 0 END;
        v_back_at := (v_back + TIME '08:00' + make_interval(mins => floor(random() * 420)::INT))
                       AT TIME ZONE v_zone;
        CONTINUE WHEN v_back_at > now();

        v_outcomes := array_fill(NULL::TEXT, ARRAY[v_copies]);
        v_outcomes[v_n] := v_outcome;
        PERFORM pg_temp.settle_at(v_loan, v_outcomes, v_back_at,
                                  CASE WHEN v_outcome IN ('LOST', 'DISCARDED') THEN v_by
                                       ELSE v_staff END);

        -- Most copies that came back damaged were repaired a few days later
        IF v_outcome = 'RETURNED_DAMAGED' AND random() < 0.75
           AND v_back_at + INTERVAL '7 days' < now() THEN
          SELECT copy_id INTO v_copy FROM loan_movement_line WHERE id = v_line;
          UPDATE copy SET damaged_at = NULL, damaged_by_id = NULL WHERE id = v_copy;
          INSERT INTO copy_condition_event (copy_id, type, actor_id, reason, created_at)
            VALUES (v_copy, 'REPAIRED', v_by, 'Reparado en la biblioteca',
                    v_back_at + make_interval(days => 2 + floor(random() * 5)::INT));
        END IF;
      END LOOP;
    END LOOP;
  END LOOP;

  -- A few everyday incidents in the rest of the school
  INSERT INTO visitor_incident (institution_id, visitor_id, type_id, library_id, recorded_by_id,
                                notes, created_at)
  SELECT v.institution_id, v.id, t.id,
         CASE WHEN v.institution_id = v_inst1 THEN v_prim ELSE v_cen END,
         CASE WHEN v.institution_id = v_inst1 THEN v_sm_lib ELSE v_sr_lib END,
         n.notes, pg_temp.school_time('America/Lima', 5 + abs(hashtext(v.name)) % 90, v.name)
  FROM (SELECT v.*, row_number() OVER (ORDER BY md5(v.name)) AS n
        FROM visitor v
        WHERE v.institution_id IN (v_inst1, v_inst2) AND v.active
          AND v.name <> ALL (v_story)) AS v
  JOIN visitor_incident_type t ON t.institution_id = v.institution_id
                              AND t.name = 'Mal comportamiento en sala'
  JOIN (VALUES (1, 'Conversaba en voz alta'), (2, NULL), (3, 'Comía en la sala'), (4, NULL),
               (5, 'Rayó una mesa'), (6, NULL)) AS n (n, notes) ON n.n = v.n;

  -- Outdated labels: the team reclassified two shared books after their labels were stuck. Each
  -- pattern follows by itself, and one copy of Mitos in Secundaria has been relabelled since.
  SELECT id INTO v_book FROM book
  WHERE organization_id = v_org AND institution_id IS NULL AND title = 'Mitos y leyendas del Perú';
  UPDATE book SET dewey_number = '398.20985', updated_at = now() - INTERVAL '5 days' WHERE id = v_book;
  PERFORM pg_temp.follow(v_book, 'DEWEY', '398.20985', v_owner, 5);

  UPDATE copy c
  SET placed_text = pg_temp.label_text(bl.layout, bl.parts, c.iteration::TEXT),
      placed_at = now() - INTERVAL '1 day', placed_by_id = v_sm_staff
  FROM book_label bl
  WHERE bl.library_id = c.library_id AND bl.book_id = c.book_id
    AND c.id = (SELECT min(id) FROM copy
                WHERE library_id = v_sec AND book_id = v_book AND status IN ('AVAILABLE', 'ON_LOAN'));

  SELECT id INTO v_book FROM book
  WHERE organization_id = v_org AND institution_id IS NULL
    AND title = 'Veinte mil leguas de viaje submarino';
  UPDATE book
  SET subcategory_id = (SELECT id FROM subcategory
                        WHERE organization_id = v_org AND institution_id IS NULL AND code = 'AVE'),
      updated_at = now() - INTERVAL '3 days'
  WHERE id = v_book;
  PERFORM pg_temp.follow(v_book, 'SUBCATEGORY', 'AVE', v_owner, 3);

  RAISE NOTICE 'Seeded % visitors, % incidents, % loans (% copies out, % overdue), % damaged copies and % outdated labels',
    (SELECT count(*) FROM visitor WHERE institution_id IN (v_inst1, v_inst2)),
    (SELECT count(*) FROM visitor_incident WHERE institution_id IN (v_inst1, v_inst2)),
    (SELECT count(*) FROM loan_movement WHERE library_id IN (v_prim, v_sec, v_cen)),
    (SELECT count(*) FROM loan_movement_line ll JOIN loan_movement m ON m.id = ll.loan_movement_id
     WHERE m.library_id IN (v_prim, v_sec, v_cen) AND ll.resolved_at IS NULL),
    (SELECT count(*) FROM loan_movement_line ll JOIN loan_movement m ON m.id = ll.loan_movement_id
     WHERE m.library_id IN (v_prim, v_sec, v_cen) AND ll.resolved_at IS NULL AND m.expires_by < now()),
    (SELECT count(*) FROM copy
     WHERE library_id IN (v_prim, v_sec, v_cen) AND damaged_at IS NOT NULL AND status = 'AVAILABLE'),
    (SELECT count(*) FROM copy c JOIN book_label bl ON bl.library_id = c.library_id AND bl.book_id = c.book_id
     WHERE c.library_id IN (v_prim, v_sec, v_cen) AND c.status IN ('AVAILABLE', 'ON_LOAN')
       AND c.placed_text <> pg_temp.label_text(bl.layout, bl.parts, c.iteration::TEXT));
END $$;

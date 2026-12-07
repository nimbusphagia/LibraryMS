-- Test activity on top of catalog.sql: visitors, loans in every state (open, overdue, partly
-- returned, returned on time and late, damaged, lost and discarded), visitors with loans in two
-- libraries, incidents that put one visitor at risk, damaged copies still on the shelves and
-- labels left outdated by catalog changes. Runs once; a second run does nothing.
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

-- A loan as LoanService makes it, p_days_ago days back: due at the end of the role's last day in
-- the institution's time zone, with undamaged copies no earlier loan still held by then
CREATE FUNCTION pg_temp.lend(p_library BIGINT, p_visitor TEXT, p_by BIGINT, p_copies INT,
                             p_days_ago INT)
RETURNS BIGINT LANGUAGE plpgsql AS $$
DECLARE
  v_at   TIMESTAMPTZ := now() - make_interval(days => p_days_ago);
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
    AND NOT EXISTS (SELECT 1 FROM loan_movement_line ll
                    WHERE ll.copy_id = c.id AND coalesce(ll.resolved_at, 'infinity') > v_at)
  ORDER BY md5(c.id || p_visitor)
  LIMIT p_copies;
  GET DIAGNOSTICS v_lent = ROW_COUNT;
  IF v_lent < p_copies THEN
    RAISE EXCEPTION 'Library % has no % copies to lend', p_library, p_copies;
  END IF;

  UPDATE copy SET status = 'ON_LOAN'
  WHERE id IN (SELECT copy_id FROM loan_movement_line WHERE loan_movement_id = v_loan);
  RETURN v_loan;
END $$;

CREATE FUNCTION pg_temp.damage(p_copy BIGINT, p_by BIGINT, p_reason TEXT, p_days_ago INT)
RETURNS VOID LANGUAGE sql AS $$
  UPDATE copy SET damaged_at = now() - make_interval(days => p_days_ago), damaged_by_id = p_by
  WHERE id = p_copy;
  INSERT INTO copy_condition_event (copy_id, type, actor_id, reason, created_at)
    VALUES (p_copy, 'DAMAGED', p_by, p_reason, now() - make_interval(days => p_days_ago));
$$;

-- Resolves the loan's lines in order as LoanResolutionService does, p_days_ago days back; a null
-- outcome leaves the line open. Lost and discarded copies leave the stock through an exit.
CREATE FUNCTION pg_temp.settle(p_loan BIGINT, p_outcomes TEXT[], p_days_ago INT, p_by BIGINT)
RETURNS VOID LANGUAGE plpgsql AS $$
DECLARE
  v_at   TIMESTAMPTZ := now() - make_interval(days => p_days_ago);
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
      PERFORM pg_temp.damage(v_line.copy_id, p_by, 'Devuelto con daños', p_days_ago);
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

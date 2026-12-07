-- Test data: two institutions with their libraries, a librarian and a staff account for each,
-- a shared catalog, a few exclusive records and labelled copies on the shelves. Runs once
-- against a database where the app already created the owner; a second run does nothing.
--
--   docker compose exec -T db sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < db/seed/catalog.sql

-- The label functions mirror LabelDeriver and LabelTextComposer, so the seeded labels are the
-- ones the app would create and a recomposition leaves them as they are.

-- Lowercase words without accents, leaving out articles unless every word is one
CREATE FUNCTION pg_temp.label_words(p_text TEXT) RETURNS TEXT[] LANGUAGE sql AS $$
  WITH w AS (
    SELECT word, n
    FROM regexp_split_to_table(
           lower(regexp_replace(normalize(coalesce(p_text, ''), NFD), '[̀-ͯ]', '', 'g')),
           '[^a-z0-9]+') WITH ORDINALITY AS s (word, n)
    WHERE word <> '')
  SELECT coalesce(
    (SELECT array_agg(word ORDER BY n) FROM w
     WHERE word <> ALL (ARRAY['el', 'la', 'los', 'las', 'lo', 'un', 'una', 'unos', 'unas', 'de',
                              'del', 'al', 'a', 'en', 'y', 'e', 'o', 'u', 'con', 'por', 'para',
                              'the', 'an'])),
    (SELECT array_agg(word ORDER BY n) FROM w));
$$;

-- Three letters, then the same starting at the 2nd or 3rd significant word
CREATE FUNCTION pg_temp.title_options(p_title TEXT) RETURNS TEXT[] LANGUAGE plpgsql AS $$
DECLARE
  w      TEXT[] := pg_temp.label_words(p_title);
  result TEXT[];
  candidate TEXT;
BEGIN
  IF w IS NULL THEN
    RETURN NULL;
  END IF;
  result := ARRAY[upper(left(array_to_string(w, ''), 3))];
  FOR s IN 1 .. least(2, cardinality(w) - 1) LOOP
    candidate := upper(left(array_to_string(w[s + 1:], ''), 3));
    IF candidate <> ALL (result) THEN
      result := result || candidate;
    END IF;
  END LOOP;
  RETURN result;
END $$;

-- Three letters of the name, then four
CREATE FUNCTION pg_temp.author_options(p_name TEXT) RETURNS TEXT[] LANGUAGE sql AS $$
  SELECT CASE WHEN length(j) > 3 THEN ARRAY[upper(left(j, 3)), upper(left(j, 4))]
              WHEN j <> '' THEN ARRAY[upper(j)] END
  FROM (SELECT array_to_string(pg_temp.label_words(p_name), '') AS j) AS joined;
$$;

-- Each part's base value (alternative 0) and its alternatives
CREATE FUNCTION pg_temp.label_options(p_book BIGINT)
RETURNS TABLE (part TEXT, alternative BIGINT, value TEXT) LANGUAGE sql AS $$
  SELECT o.part, o.n - 1, o.value
  FROM book b
  LEFT JOIN author a ON a.id = b.author_id
  LEFT JOIN category c ON c.id = b.category_id
  LEFT JOIN subcategory sc ON sc.id = b.subcategory_id
  CROSS JOIN LATERAL (
    SELECT 'CATEGORY', 1::BIGINT, c.code
    UNION ALL SELECT 'SUBCATEGORY', 1, sc.code
    UNION ALL SELECT 'DEWEY', 1, b.dewey_number
    UNION ALL SELECT 'COLLECTION_VOLUME', 1, b.collection_volume::TEXT
    UNION ALL SELECT 'SERIES_VOLUME', 1, b.series_volume::TEXT
    UNION ALL SELECT 'TITLE', t.n, t.v FROM unnest(pg_temp.title_options(b.title)) WITH ORDINALITY AS t (v, n)
    UNION ALL SELECT 'AUTHOR_LETTERS', t.n, t.v
              FROM unnest(pg_temp.author_options(coalesce(a.last_name, a.first_name))) WITH ORDINALITY AS t (v, n)
  ) AS o (part, n, value)
  WHERE b.id = p_book AND o.value IS NOT NULL;
$$;

-- The parts of a layout in reading order, the copy number aside
CREATE FUNCTION pg_temp.label_rules(p_layout JSONB)
RETURNS TABLE (part TEXT, required BOOLEAN, ord BIGINT) LANGUAGE sql AS $$
  SELECT r.rule ->> 'part', (r.rule ->> 'required')::BOOLEAN, row_number() OVER (ORDER BY l.n, r.n)
  FROM jsonb_array_elements(p_layout -> 'lines') WITH ORDINALITY AS l (line, n)
  CROSS JOIN LATERAL jsonb_array_elements(l.line -> 'parts') WITH ORDINALITY AS r (rule, n)
  WHERE r.rule ->> 'part' <> 'COPY_NUMBER';
$$;

-- Lines joined with " / ", parts without a value skipped. A null copy number gives the code and
-- the U+001F mark gives the text template.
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

DO $$
DECLARE
  v_org      BIGINT;
  v_owner    BIGINT;
  v_inst1    BIGINT;
  v_inst2    BIGINT;
  v_spring   BIGINT;
  v_native   BIGINT;
  v_lib      BIGINT;
  v_movement BIGINT;
  v_scheme    BIGINT;
  v_layout    JSONB;
  v_librarian BIGINT;
  v_book      BIGINT;
  v_parts     JSONB;
  v_missing   BOOLEAN;
  v_try       JSONB;
  v_code      TEXT;
  v_label     BIGINT;
  -- The first code the table suggests for each author, picked by hand as a librarian would
  v_malaga    JSONB := '{"Lewis": "L54", "Rowling": "R87", "Quino": "Q7", "García Lorca": "G25",
    "Conan Doyle": "C74", "de Saint-Exupéry": "D45", "Christie": "Ch84", "Neruda": "N44",
    "Vargas Llosa": "V28", "Huxley": "H97", "Bradbury": "B81", "Borges": "B74",
    "García Márquez": "G25", "Verne": "V52", "Sagan": "S16", "Hawking": "H27", "Cortázar": "C78",
    "Arguedas": "A69", "Hemingway": "H38", "Dahl": "D12", "de Cervantes": "D23",
    "Vallejo": "V24", "Huamán": "H82"}';
BEGIN
  SELECT organization_id, id INTO v_org, v_owner FROM account WHERE role = 'OWNER' ORDER BY id LIMIT 1;
  IF v_org IS NULL THEN
    RAISE EXCEPTION 'No owner yet: start the app once before seeding';
  END IF;
  IF EXISTS (SELECT 1 FROM institution WHERE organization_id = v_org AND name = 'Colegio San Martín') THEN
    RAISE NOTICE 'Already seeded';
    RETURN;
  END IF;

  SELECT id INTO v_spring FROM label_scheme WHERE organization_id IS NULL AND name = 'Spring';
  SELECT id INTO v_native FROM label_scheme WHERE organization_id IS NULL AND name = 'Native';

  -- Institutions, copying the organization's templates as InstitutionCreatedEvent does
  INSERT INTO institution (organization_id, name) VALUES (v_org, 'Colegio San Martín')
    RETURNING id INTO v_inst1;
  INSERT INTO institution (organization_id, name) VALUES (v_org, 'Colegio Santa Rosa')
    RETURNING id INTO v_inst2;

  -- Every seeded account signs in with password123
  INSERT INTO account (organization_id, institution_id, username, password_hash, full_name, role)
  VALUES
    (v_org, v_inst1, 'sanmartin.bibliotecario', '{bcrypt}$2a$10$ak4ijktlWcKOXFgOWv4J0Ou0kCvhgXhLOeLCgcnWAZy1n6q4e8etu',
     'Bibliotecario San Martín', 'LIBRARIAN'),
    (v_org, v_inst1, 'sanmartin.staff', '{bcrypt}$2a$10$ak4ijktlWcKOXFgOWv4J0Ou0kCvhgXhLOeLCgcnWAZy1n6q4e8etu',
     'Staff San Martín', 'STAFF'),
    (v_org, v_inst2, 'santarosa.bibliotecario', '{bcrypt}$2a$10$ak4ijktlWcKOXFgOWv4J0Ou0kCvhgXhLOeLCgcnWAZy1n6q4e8etu',
     'Bibliotecario Santa Rosa', 'LIBRARIAN'),
    (v_org, v_inst2, 'santarosa.staff', '{bcrypt}$2a$10$ak4ijktlWcKOXFgOWv4J0Ou0kCvhgXhLOeLCgcnWAZy1n6q4e8etu',
     'Staff Santa Rosa', 'STAFF');

  INSERT INTO visitor_role (organization_id, institution_id, name, requires_grade, max_days,
                            max_active_loans, overdue_block_threshold, grace_days)
  SELECT v_org, i.id, r.name, r.requires_grade, r.max_days, r.max_active_loans,
         r.overdue_block_threshold, r.grace_days
  FROM visitor_role r CROSS JOIN (VALUES (v_inst1), (v_inst2)) AS i (id)
  WHERE r.organization_id = v_org AND r.institution_id IS NULL;

  INSERT INTO school_grade (organization_id, institution_id, level, grade)
  SELECT v_org, i.id, g.level, g.grade
  FROM school_grade g CROSS JOIN (VALUES (v_inst1), (v_inst2)) AS i (id)
  WHERE g.organization_id = v_org AND g.institution_id IS NULL;

  INSERT INTO library (institution_id, name, label_scheme_id) VALUES
    (v_inst1, 'Biblioteca Primaria', v_spring),
    (v_inst1, 'Biblioteca Secundaria', v_spring),
    (v_inst2, 'Biblioteca Central', v_native);

  INSERT INTO shelf (library_id, name, is_default)
  SELECT l.id, s.name, s.name = 'General'
  FROM library l CROSS JOIN (VALUES ('General'), ('Narrativa'), ('Referencia')) AS s (name)
  WHERE l.institution_id IN (v_inst1, v_inst2);

  -- Shared catalog
  INSERT INTO author (organization_id, first_name, last_name) VALUES
    (v_org, 'Gabriel', 'García Márquez'),
    (v_org, 'Mario', 'Vargas Llosa'),
    (v_org, 'José María', 'Arguedas'),
    (v_org, 'Jorge Luis', 'Borges'),
    (v_org, 'Julio', 'Cortázar'),
    (v_org, 'Pablo', 'Neruda'),
    (v_org, 'César', 'Vallejo'),
    (v_org, 'Federico', 'García Lorca'),
    (v_org, 'Miguel', 'de Cervantes'),
    (v_org, 'J. K.', 'Rowling'),
    (v_org, 'C. S.', 'Lewis'),
    (v_org, 'Antoine', 'de Saint-Exupéry'),
    (v_org, 'Julio', 'Verne'),
    (v_org, 'Ernest', 'Hemingway'),
    (v_org, 'Ray', 'Bradbury'),
    (v_org, 'Aldous', 'Huxley'),
    (v_org, 'Arthur', 'Conan Doyle'),
    (v_org, 'Agatha', 'Christie'),
    (v_org, 'Roald', 'Dahl'),
    (v_org, 'Quentin', 'Blake'),
    (v_org, 'Stephen', 'Hawking'),
    (v_org, 'Carl', 'Sagan'),
    (v_org, 'Quino', NULL);

  INSERT INTO publisher (organization_id, name) VALUES
    (v_org, 'Alfaguara'), (v_org, 'Salamandra'), (v_org, 'SM'), (v_org, 'Norma'),
    (v_org, 'Planeta'), (v_org, 'Debolsillo'), (v_org, 'Lumen'), (v_org, 'Crítica');

  INSERT INTO collection (organization_id, name, code, publisher_id)
  SELECT v_org, c.name, c.code, p.id
  FROM (VALUES ('Alfaguara Infantil', 'AI', 'Alfaguara'),
               ('Clásicos', NULL, 'Debolsillo')) AS c (name, code, publisher)
  JOIN publisher p ON p.organization_id = v_org AND p.institution_id IS NULL AND p.name = c.publisher;

  INSERT INTO series (organization_id, name, author_id)
  SELECT v_org, s.name, a.id
  FROM (VALUES ('Harry Potter', 'Rowling'),
               ('Las crónicas de Narnia', 'Lewis'),
               ('Mafalda', 'Quino')) AS s (name, author)
  JOIN author a ON a.organization_id = v_org AND a.institution_id IS NULL
               AND COALESCE(a.last_name, a.first_name) = s.author;

  INSERT INTO category (organization_id, name, code) VALUES
    (v_org, 'Narrativa', 'NAR'), (v_org, 'Poesía', 'POE'), (v_org, 'Teatro', 'TEA'),
    (v_org, 'Informativo', 'INF'), (v_org, 'Historieta', 'HIS');

  INSERT INTO subcategory (organization_id, name, code, category_id)
  SELECT v_org, s.name, s.code, c.id
  FROM (VALUES ('Realista', 'REA', 'NAR'), ('Fantasía', 'FAN', 'NAR'),
               ('Ciencia ficción', 'CF', 'NAR'), ('Aventura', 'AVE', 'NAR'),
               ('Policial', 'POL', 'NAR'), ('Mitos y leyendas', 'MIT', 'NAR'),
               ('Ciencias', 'CIE', 'INF'), ('Humor', 'HUM', 'HIS')) AS s (name, code, category)
  JOIN category c ON c.organization_id = v_org AND c.institution_id IS NULL AND c.code = s.category;

  INSERT INTO tag (organization_id, name) VALUES
    (v_org, 'Plan lector'), (v_org, 'Clásico'), (v_org, 'Premio Nobel');

  -- Authors match on last name, or first name when there is none
  INSERT INTO book (organization_id, title, author_id, publisher_id,
                    collection_id, collection_volume, series_id, series_volume,
                    category_id, subcategory_id, dewey_number, country, publication_year,
                    page_count, isbn)
  SELECT v_org, b.title, a.id, p.id, co.id, b.collection_volume, se.id, b.series_volume,
         c.id, sc.id, b.dewey, b.country, b.year, b.pages, b.isbn
  FROM (VALUES
    ('Cien años de soledad', 'García Márquez', 'Debolsillo', 'Clásicos', NULL, NULL, NULL, 'NAR', 'REA', '863', 'CO', 1967, 471, '9788497591539'),
    ('El coronel no tiene quien le escriba', 'García Márquez', 'Debolsillo', NULL, NULL, NULL, NULL, 'NAR', 'REA', '863', 'CO', 1961, 104, '9788497570725'),
    ('La ciudad y los perros', 'Vargas Llosa', 'Alfaguara', NULL, NULL, NULL, NULL, 'NAR', 'REA', '863', 'PE', 1963, 448, '9788420449913'),
    ('Los ríos profundos', 'Arguedas', 'Alfaguara', NULL, NULL, NULL, NULL, 'NAR', 'REA', '863', 'PE', 1958, 272, '9788420429106'),
    ('Ficciones', 'Borges', 'Debolsillo', 'Clásicos', NULL, NULL, NULL, 'NAR', 'FAN', '863', 'AR', 1944, 224, '9788497508292'),
    ('Rayuela', 'Cortázar', 'Alfaguara', NULL, NULL, NULL, NULL, 'NAR', 'REA', '863', 'AR', 1963, 600, '9788420487489'),
    ('Veinte poemas de amor y una canción desesperada', 'Neruda', 'Planeta', NULL, NULL, NULL, NULL, 'POE', NULL, '861', 'CL', 1924, 96, '9788408066675'),
    ('Los heraldos negros', 'Vallejo', 'Planeta', NULL, NULL, NULL, NULL, 'POE', NULL, '861', 'PE', 1919, 160, '9788408045861'),
    ('Bodas de sangre', 'García Lorca', 'Planeta', NULL, NULL, NULL, NULL, 'TEA', NULL, '862', 'ES', 1933, 128, '9788408025054'),
    ('Don Quijote de la Mancha', 'de Cervantes', 'Alfaguara', NULL, NULL, NULL, NULL, 'NAR', 'AVE', '863', 'ES', 1605, 1376, '9788420404240'),
    ('Harry Potter y la piedra filosofal', 'Rowling', 'Salamandra', NULL, NULL, 'Harry Potter', 1, 'NAR', 'FAN', '823', 'GB', 1997, 256, '9788478383436'),
    ('Harry Potter y la cámara secreta', 'Rowling', 'Salamandra', NULL, NULL, 'Harry Potter', 2, 'NAR', 'FAN', '823', 'GB', 1998, 288, '9788478362622'),
    ('Harry Potter y el prisionero de Azkaban', 'Rowling', 'Salamandra', NULL, NULL, 'Harry Potter', 3, 'NAR', 'FAN', '823', 'GB', 1999, 360, '9788478341818'),
    ('El león, la bruja y el ropero', 'Lewis', 'Planeta', NULL, NULL, 'Las crónicas de Narnia', 1, 'NAR', 'FAN', '823', 'GB', 1950, 192, '9788408021001'),
    ('El príncipe Caspian', 'Lewis', 'Planeta', NULL, NULL, 'Las crónicas de Narnia', 2, 'NAR', 'FAN', '823', 'GB', 1951, 224, '9788408000198'),
    ('El principito', 'de Saint-Exupéry', 'Salamandra', NULL, NULL, NULL, NULL, 'NAR', 'FAN', '843', 'FR', 1943, 96, '9788478379385'),
    ('Veinte mil leguas de viaje submarino', 'Verne', 'SM', NULL, NULL, NULL, NULL, 'NAR', 'CF', '843', 'FR', 1870, 448, '9788467558579'),
    ('La vuelta al mundo en ochenta días', 'Verne', 'SM', NULL, NULL, NULL, NULL, 'NAR', 'AVE', '843', 'FR', 1872, 256, '9788467537765'),
    ('El viejo y el mar', 'Hemingway', 'Debolsillo', NULL, NULL, NULL, NULL, 'NAR', 'REA', '813', 'US', 1952, 128, '9788497516952'),
    ('Fahrenheit 451', 'Bradbury', 'Debolsillo', NULL, NULL, NULL, NULL, 'NAR', 'CF', '813', 'US', 1953, 192, '9788497596145'),
    ('Un mundo feliz', 'Huxley', 'Debolsillo', 'Clásicos', NULL, NULL, NULL, 'NAR', 'CF', '823', 'GB', 1932, 288, '9788497575331'),
    ('Estudio en escarlata', 'Conan Doyle', 'Norma', NULL, NULL, NULL, NULL, 'NAR', 'POL', '823', 'GB', 1887, 176, '9789580454526'),
    ('Asesinato en el Orient Express', 'Christie', 'Planeta', NULL, NULL, NULL, NULL, 'NAR', 'POL', '823', 'GB', 1934, 256, '9788408033714'),
    ('Matilda', 'Dahl', 'Alfaguara', 'Alfaguara Infantil', 1, NULL, NULL, 'NAR', 'FAN', '823', 'GB', 1988, 240, '9788420412900'),
    ('Charlie y la fábrica de chocolate', 'Dahl', 'Alfaguara', 'Alfaguara Infantil', 2, NULL, NULL, 'NAR', 'FAN', '823', 'GB', 1964, 192, '9788420492094'),
    ('Breve historia del tiempo', 'Hawking', 'Crítica', NULL, NULL, NULL, NULL, 'INF', 'CIE', '523.1', 'GB', 1988, 256, '9788498471281'),
    ('Cosmos', 'Sagan', 'Planeta', NULL, NULL, NULL, NULL, 'INF', 'CIE', '520', 'US', 1980, 384, '9788408050476'),
    ('Mitos y leyendas del Perú', NULL, 'Norma', NULL, NULL, NULL, NULL, 'NAR', 'MIT', '398.2', 'PE', 2005, 144, NULL),
    ('Toda Mafalda 1', 'Quino', 'Lumen', NULL, NULL, 'Mafalda', 1, 'HIS', 'HUM', '741.5', 'AR', 1966, 64, '9788426429667'),
    ('Toda Mafalda 2', 'Quino', 'Lumen', NULL, NULL, 'Mafalda', 2, 'HIS', 'HUM', '741.5', 'AR', 1967, 64, '9788426408853')
  ) AS b (title, author, publisher, collection, collection_volume, series,
          series_volume, category, subcategory, dewey, country, year, pages, isbn)
  LEFT JOIN author a ON a.organization_id = v_org AND a.institution_id IS NULL
                    AND COALESCE(a.last_name, a.first_name) = b.author
  LEFT JOIN publisher p ON p.organization_id = v_org AND p.institution_id IS NULL
                       AND p.name = b.publisher
  LEFT JOIN collection co ON co.publisher_id = p.id AND co.name = b.collection
  LEFT JOIN series se ON se.author_id = a.id AND se.name = b.series
  LEFT JOIN category c ON c.organization_id = v_org AND c.institution_id IS NULL
                      AND c.code = b.category
  LEFT JOIN subcategory sc ON sc.category_id = c.id AND sc.code = b.subcategory;

  INSERT INTO book_tag (book_id, tag_id)
  SELECT b.id, t.id
  FROM book b
  JOIN tag t ON t.organization_id = v_org AND t.institution_id IS NULL
  WHERE b.organization_id = v_org
    AND ((t.name = 'Plan lector' AND b.title IN ('Los ríos profundos', 'El principito', 'Matilda', 'La ciudad y los perros'))
      OR (t.name = 'Clásico' AND b.publication_year < 1950)
      OR (t.name = 'Premio Nobel' AND b.author_id IN (
            SELECT id FROM author WHERE last_name IN ('García Márquez', 'Vargas Llosa', 'Neruda', 'Hemingway'))));

  -- Exclusive to Colegio San Martín: its own publisher and books, built on shared records
  INSERT INTO publisher (organization_id, institution_id, name)
    VALUES (v_org, v_inst1, 'Ediciones San Martín');
  INSERT INTO author (organization_id, institution_id, first_name, last_name)
    VALUES (v_org, v_inst1, 'Rosa', 'Huamán');

  INSERT INTO book (organization_id, institution_id, title, author_id, publisher_id,
                    category_id, subcategory_id, dewey_number, country, publication_year,
                    page_count)
  SELECT v_org, v_inst1, b.title, a.id, p.id, c.id, sc.id, b.dewey, 'PE', b.year, b.pages
  FROM (VALUES ('Cuentos de la promoción 2025', NULL, 'REA', '863', 2025, 88),
               ('Leyendas de nuestro barrio', 'Huamán', 'MIT', '398.2', 2024, 72))
       AS b (title, author, subcategory, dewey, year, pages)
  JOIN publisher p ON p.institution_id = v_inst1 AND p.name = 'Ediciones San Martín'
  JOIN category c ON c.organization_id = v_org AND c.institution_id IS NULL AND c.code = 'NAR'
  JOIN subcategory sc ON sc.category_id = c.id AND sc.code = b.subcategory
  LEFT JOIN author a ON a.institution_id = v_inst1 AND a.last_name = b.author;

  -- Each author above is the book's only writer, as the app keeps author_id = first writer
  INSERT INTO book_contributor (book_id, position, author_id, role)
  SELECT id, 0, author_id, 'WRITER' FROM book WHERE organization_id = v_org AND author_id IS NOT NULL;

  INSERT INTO book_contributor (book_id, position, author_id, role)
  SELECT b.id, 1, a.id, 'ILLUSTRATOR'
  FROM book b
  JOIN author a ON a.organization_id = v_org AND a.institution_id IS NULL AND a.last_name = 'Blake'
  WHERE b.organization_id = v_org
    AND b.title IN ('Matilda', 'Charlie y la fábrica de chocolate');

  -- Copies, unlabeled, each library under one signed purchase entry. Informative books go to
  -- Referencia, narrative to Narrativa, the rest to the default shelf.
  FOR v_lib IN SELECT id FROM library WHERE institution_id IN (v_inst1, v_inst2) ORDER BY id LOOP
    INSERT INTO stock_movement (library_id, type, reason, signed_by_id, notes)
      VALUES (v_lib, 'ENTRY', 'PURCHASE', v_owner, 'Datos de prueba')
      RETURNING id INTO v_movement;

    INSERT INTO copy (library_id, book_id, shelf_id, iteration)
    SELECT l.id, b.id, s.id, n
    FROM library l
    JOIN book b ON b.organization_id = v_org
               AND (b.institution_id IS NULL OR b.institution_id = l.institution_id)
    LEFT JOIN category c ON c.id = b.category_id
    JOIN shelf s ON s.library_id = l.id
                AND s.name = CASE c.code WHEN 'INF' THEN 'Referencia'
                                         WHEN 'NAR' THEN 'Narrativa'
                                         ELSE 'General' END
    CROSS JOIN LATERAL generate_series(1, 1 + (b.id + l.id) % 3) AS n
    WHERE l.id = v_lib
      -- Secundaria skips the children's books, Santa Rosa holds about two thirds of the catalog
      AND NOT (l.name = 'Biblioteca Secundaria' AND EXISTS (
            SELECT 1 FROM collection WHERE id = b.collection_id AND name = 'Alfaguara Infantil'))
      AND NOT (l.institution_id = v_inst2 AND b.id % 3 = 0);

    INSERT INTO stock_movement_line (movement_id, copy_id)
    SELECT v_movement, id FROM copy WHERE library_id = v_lib;
  END LOOP;

  -- Labels, created and stuck by each institution's librarian: the library's scheme with the
  -- derived values, plus the author's Malaga code. A book missing a required part (Native needs
  -- an author and a subcategory) stays without a label.
  FOR v_lib, v_scheme, v_layout, v_librarian IN
    SELECT l.id, s.id, s.layout, a.id
    FROM library l
    JOIN label_scheme s ON s.id = l.label_scheme_id
    JOIN account a ON a.institution_id = l.institution_id AND a.role = 'LIBRARIAN'
    WHERE l.institution_id IN (v_inst1, v_inst2)
    ORDER BY l.id
  LOOP
    FOR v_book IN SELECT DISTINCT book_id FROM copy WHERE library_id = v_lib ORDER BY book_id LOOP
      SELECT jsonb_object_agg(r.part, jsonb_build_object('value', v.value, 'origin', v.origin))
               FILTER (WHERE v.value IS NOT NULL),
             bool_or(r.required AND v.value IS NULL)
        INTO v_parts, v_missing
      FROM pg_temp.label_rules(v_layout) r
      LEFT JOIN LATERAL (
        SELECT o.value, 'DERIVED' FROM pg_temp.label_options(v_book) o
        WHERE o.part = r.part AND o.alternative = 0
        UNION ALL
        SELECT v_malaga ->> coalesce(a.last_name, a.first_name), 'MANUAL'
        FROM book b JOIN author a ON a.id = b.author_id
        WHERE b.id = v_book AND r.part = 'AUTHOR_MALAGA'
      ) AS v (value, origin) ON true;
      CONTINUE WHEN v_missing;

      -- A code another book has takes the first free alternative, trying the title's first
      v_code := NULL;
      FOR v_try IN
        SELECT jsonb_set(v_parts, ARRAY[o.part, 'value'], to_jsonb(o.value))
        FROM pg_temp.label_rules(v_layout) r
        JOIN pg_temp.label_options(v_book) o ON o.part = r.part
        ORDER BY o.alternative > 0, r.part <> 'TITLE', r.ord, o.alternative
      LOOP
        v_code := pg_temp.label_text(v_layout, v_try, NULL);
        EXIT WHEN NOT EXISTS (
          SELECT 1 FROM book_label WHERE library_id = v_lib AND lower(code) = lower(v_code));
        v_code := NULL;
      END LOOP;
      CONTINUE WHEN v_code IS NULL;

      INSERT INTO book_label (library_id, book_id, scheme_id, layout, parts, code, text_template)
        VALUES (v_lib, v_book, v_scheme, v_layout, v_try, v_code,
                pg_temp.label_text(v_layout, v_try, E'\x1F'))
        RETURNING id INTO v_label;
      INSERT INTO book_label_revision (book_label_id, revision_number, scheme_id, parts, code,
                                       changed_by_id, change_reason)
        VALUES (v_label, 1, v_scheme, v_try, v_code, v_librarian, 'Initial label');
      UPDATE copy SET placed_text = pg_temp.label_text(v_layout, v_try, iteration::TEXT),
                      placed_at = now(), placed_by_id = v_librarian
      WHERE library_id = v_lib AND book_id = v_book;
    END LOOP;
  END LOOP;

  RAISE NOTICE 'Seeded % books, % copies and % labels',
    (SELECT count(*) FROM book WHERE organization_id = v_org),
    (SELECT count(*) FROM copy c JOIN library l ON l.id = c.library_id
     WHERE l.institution_id IN (v_inst1, v_inst2)),
    (SELECT count(*) FROM book_label bl JOIN library l ON l.id = bl.library_id
     WHERE l.institution_id IN (v_inst1, v_inst2));
END $$;

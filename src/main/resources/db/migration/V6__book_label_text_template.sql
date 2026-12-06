-- A pattern's text with a mark (U+001F) for the copy number, so a copy's label state can be
-- worked out in a query: replacing the mark with its number gives the text it should show
ALTER TABLE book_label ADD COLUMN text_template TEXT;

-- Composed like LabelTextComposer: each part with its prefix, parts without a value and empty
-- lines skipped, the parts of a line joined by its separator and the lines by ' / '
UPDATE book_label bl
SET text_template = COALESCE(
    (SELECT string_agg(line.text, ' / ' ORDER BY l.ord)
     FROM jsonb_array_elements(bl.layout -> 'lines') WITH ORDINALITY AS l (line, ord)
     CROSS JOIN LATERAL (
         SELECT string_agg(COALESCE(r.rule ->> 'prefix', '') || v.value,
                           COALESCE(l.line ->> 'separator', '') ORDER BY r.ord) AS text
         FROM jsonb_array_elements(l.line -> 'parts') WITH ORDINALITY AS r (rule, ord)
         CROSS JOIN LATERAL (
             SELECT CASE
                        WHEN r.rule ->> 'part' = 'COPY_NUMBER' THEN E'\x1F'
                        ELSE bl.parts -> (r.rule ->> 'part') ->> 'value'
                    END AS value
         ) v
         WHERE v.value IS NOT NULL
     ) line
     WHERE line.text IS NOT NULL),
    '');

ALTER TABLE book_label ALTER COLUMN text_template SET NOT NULL;

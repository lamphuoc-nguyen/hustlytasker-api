-- Invoice editor, owner decision 2026-10-19 (release report question 3): invoices issued by the legacy Next.js app show
-- their OWN presentation data again. That app froze what the admin had typed on the sheet in "Invoice"."clientSnapshot"
-- (its "presentationSnapshot", src/actions/invoice-actions.ts createInvoiceRecord, written from 2026-07-20 by the desktop
-- InvoiceModal only; the mobile flow never wrote it): seven optional keys, every value a string —
--     agencyName, clientName, clientAddress, customTitle, dueDateLabel, paymentLink, currency.
-- V99 gave the editor its own fields for the same things; nothing reads the legacy keys. This migration copies each legacy
-- value into the field that now carries it:
--     customTitle    -> "Invoice".title                       (NOT when it is exactly the legacy default "INVOICE": the old
--                                                             sheet printed the title as stored, so "Invoice" is kept)
--     dueDateLabel   -> "Invoice"."dueDateLabel"              (NOT when it is the legacy default "Due Date", any case: both
--                                                             the old sheet and the new one print the label upper-cased)
--     paymentLink    -> "Invoice"."paymentLink"               (only an http(s) link the editor itself would accept —
--                                                             InvoiceSheet.paymentLink, i.e. java.net.URI finds a host; a
--                                                             bare domain such as "paypal.me/x" gets "https://"; any other
--                                                             text is left out — the preview SQL lists it)
--     clientName     -> "clientSnapshot".name                 (the BILL TO block, V99 shape)
--     clientAddress  -> "clientSnapshot".address
--     agencyName     -> "billingSnapshot".issuerName          (NOT the legacy placeholder "Agency Manager", the old
--                                                             product name the modal prefilled — D-OC-4 retired it)
--     currency       -> "billingSnapshot".currency            (≤ 8 characters, one line)
-- Text is cleaned like the editor cleans it (InvoiceSheet.text): composed (NFC), CR/CRLF -> LF, control characters
-- dropped, trailing blanks of each line and both ends trimmed, cut at the editor's limit (120; the address 2000). A value
-- that is not a JSON string, or is blank after cleaning, is ignored (the legacy app read only non-blank strings).
--
-- Rules:
--   * A field is written ONLY where it is still empty (NULL / missing / JSON null / blank) — never over data the new app
--     wrote. One exception, the issuer name: V79 back-filled "billingSnapshot".issuerName of every legacy invoice with the
--     agency's name, a default, not what the old app printed. On a row the new app never wrote (no V99 key in either
--     snapshot: name/address/email, issuerAddress/issuerEmail) that back-filled name is replaced by the legacy agencyName,
--     and the replaced value is kept in the marker below.
--   * The legacy keys are never removed or changed: they stay for audit and for the restore below.
--   * Each converted row gets "clientSnapshot".legacyConversion = {"migration": "V100", "fields": [what was written],
--     "previous": {field: value it replaced, when there was one}}. Readers whitelist their keys (IssuedClientSnapshot), so
--     the marker never reaches a client. A row with nothing to convert is not touched at all (no marker).
--   * Idempotent: a row carrying the marker is skipped, and a row with nothing to write is never updated, so a second run
--     updates no row. "updatedAt" is not touched (a presentation fix, not an edit of the invoice).
--   * Works on the production cutover chain (legacy Prisma schema, Flyway baseline 1 -> latest: V79 and V99 run first) and
--     on a database already at V99. One set-based UPDATE that only reads the snapshots of rows holding a legacy key and
--     writes only the rows that change; no table rewrite, no new index.
-- A legacy invoice without any of these keys (issued before 2026-07-20, or by the mobile flow) is untouched and looks
-- exactly as before. Money, lines, status and dates are never read or written here.
--
-- Read-only preview of what this changes: QA-OUTPUT/invoice-editor/legacy-invoice-conversion-preview.sql.
--
-- Restore (manual; puts every converted row back exactly as it was before V100, using the marker):
--   UPDATE "Invoice" i SET
--     title          = CASE WHEN m.f ? 'title'        THEN m.p ->> 'title'        ELSE i.title END,
--     "dueDateLabel" = CASE WHEN m.f ? 'dueDateLabel' THEN m.p ->> 'dueDateLabel' ELSE i."dueDateLabel" END,
--     "paymentLink"  = CASE WHEN m.f ? 'paymentLink'  THEN m.p ->> 'paymentLink'  ELSE i."paymentLink" END,
--     "clientSnapshot" = (i."clientSnapshot" - 'legacyConversion'
--             - CASE WHEN m.f ? 'billTo.name'    THEN 'name'    ELSE '' END
--             - CASE WHEN m.f ? 'billTo.address' THEN 'address' ELSE '' END)
--         || CASE WHEN m.p ? 'billTo.name'    THEN jsonb_build_object('name', m.p -> 'billTo.name')       ELSE '{}' END
--         || CASE WHEN m.p ? 'billTo.address' THEN jsonb_build_object('address', m.p -> 'billTo.address') ELSE '{}' END,
--     "billingSnapshot" = CASE WHEN m.f ? 'issuer.name' OR m.f ? 'currency' THEN (i."billingSnapshot"
--             - CASE WHEN m.f ? 'issuer.name' THEN 'issuerName' ELSE '' END
--             - CASE WHEN m.f ? 'currency'    THEN 'currency'   ELSE '' END)
--         || CASE WHEN m.p ? 'issuer.name' THEN jsonb_build_object('issuerName', m.p -> 'issuer.name') ELSE '{}' END
--         || CASE WHEN m.p ? 'currency'    THEN jsonb_build_object('currency', m.p -> 'currency')      ELSE '{}' END
--         ELSE i."billingSnapshot" END
--   FROM (SELECT id, "clientSnapshot" -> 'legacyConversion' -> 'fields' AS f,
--                "clientSnapshot" -> 'legacyConversion' -> 'previous' AS p
--         FROM "Invoice" WHERE jsonb_typeof("clientSnapshot") = 'object' AND "clientSnapshot" ? 'legacyConversion') m
--   WHERE i.id = m.id;
--   DELETE FROM flyway_schema_history WHERE version = '100';

WITH legacy AS (
    -- Rows the legacy app wrote a presentation snapshot for, not converted yet.
    SELECT i.id,
           i."clientSnapshot"  AS cs,
           i."billingSnapshot" AS bs,
           i.title             AS old_title,
           i."dueDateLabel"    AS old_due_label,
           i."paymentLink"     AS old_link,
           jsonb_typeof(i."billingSnapshot") = 'object' AS bs_object,
           -- Did the new app write either snapshot (the V99 shapes)? Then its issuer name is the new app's data too.
           (i."clientSnapshot" ?| ARRAY['name', 'address', 'email']
               OR (jsonb_typeof(i."billingSnapshot") = 'object'
                   AND i."billingSnapshot" ?| ARRAY['issuerAddress', 'issuerEmail'])) AS new_app_row
    FROM "Invoice" i
    WHERE jsonb_typeof(i."clientSnapshot") = 'object'
      AND i."clientSnapshot" ?| ARRAY['agencyName', 'clientName', 'clientAddress', 'customTitle', 'dueDateLabel',
                                      'paymentLink', 'currency']
      AND NOT (i."clientSnapshot" ? 'legacyConversion')
),
cleaned AS (
    SELECT l.*, v.*
    FROM legacy l
    CROSS JOIN LATERAL (
        SELECT max(c.txt) FILTER (WHERE c.key = 'customTitle')   AS title_txt,
               max(c.txt) FILTER (WHERE c.key = 'dueDateLabel')  AS due_txt,
               max(c.txt) FILTER (WHERE c.key = 'paymentLink')   AS link_txt,
               max(c.txt) FILTER (WHERE c.key = 'clientName')    AS name_txt,
               max(c.txt) FILTER (WHERE c.key = 'clientAddress') AS address_txt,
               max(c.txt) FILTER (WHERE c.key = 'currency')      AS currency_txt,
               max(c.txt) FILTER (WHERE c.key = 'agencyName')    AS agency_txt
        FROM (
            SELECT e.key,
                   -- InvoiceSheet.text: NFC, CR/CRLF -> LF, control characters dropped, blanks before a line break and
                   -- both ends trimmed, cut at the limit (and trimmed again); blank -> NULL. A link and a currency are not
                   -- cut: one that is too long is refused below instead.
                   nullif(btrim(left(btrim(regexp_replace(regexp_replace(
                       replace(replace(
                           CASE WHEN current_setting('server_encoding') = 'UTF8'
                                THEN normalize(e.value #>> '{}', NFC) ELSE e.value #>> '{}' END,
                           E'\r\n', E'\n'), E'\r', E'\n'),
                       '[\u0001-\u0008\u000B\u000C\u000E-\u001F\u007F]', '', 'g'),
                       '[ \t]+\n', E'\n', 'g'), E' \t\n'),
                       CASE e.key WHEN 'clientAddress' THEN 2000 WHEN 'paymentLink' THEN 100000
                                  WHEN 'currency' THEN 100000 ELSE 120 END), E' \t\n'), '') AS txt
            FROM jsonb_each(l.cs) e
            WHERE e.key IN ('agencyName', 'clientName', 'clientAddress', 'customTitle', 'dueDateLabel', 'paymentLink',
                            'currency')
              AND jsonb_typeof(e.value) = 'string'
        ) c
    ) v
),
checked AS (
    SELECT c.*,
           -- Is the field still empty (NULL / missing / JSON null / blank)? Only an empty field is written (rules above).
           (c.old_title ~ '\S') IS NOT TRUE     AS title_empty,
           (c.old_due_label ~ '\S') IS NOT TRUE AS due_empty,
           (c.old_link ~ '\S') IS NOT TRUE      AS link_empty,
           (c.cs -> 'name' IS NULL OR jsonb_typeof(c.cs -> 'name') = 'null'
               OR (jsonb_typeof(c.cs -> 'name') = 'string' AND (c.cs ->> 'name') !~ '\S')) AS name_empty,
           (c.cs -> 'address' IS NULL OR jsonb_typeof(c.cs -> 'address') = 'null'
               OR (jsonb_typeof(c.cs -> 'address') = 'string' AND (c.cs ->> 'address') !~ '\S')) AS address_empty,
           (c.bs_object AND (c.bs -> 'currency' IS NULL OR jsonb_typeof(c.bs -> 'currency') = 'null'
               OR (jsonb_typeof(c.bs -> 'currency') = 'string' AND (c.bs ->> 'currency') !~ '\S'))) AS currency_empty,
           (c.bs_object AND (c.bs -> 'issuerName' IS NULL OR jsonb_typeof(c.bs -> 'issuerName') = 'null'
               OR (jsonb_typeof(c.bs -> 'issuerName') = 'string' AND (c.bs ->> 'issuerName') !~ '\S'))) AS issuer_empty,
           -- The legacy defaults the old modal prefilled: they carry nothing the new defaults do not already print. The
           -- title is compared exactly (the old sheet printed it as stored, the new one prints "INVOICE" when empty); the
           -- due label and the agency placeholder in any case (the label prints upper-cased on both sheets).
           c.title_txt = 'INVOICE'                AS title_default,
           upper(c.due_txt) = 'DUE DATE'          AS due_default,
           upper(c.agency_txt) = 'AGENCY MANAGER' AS agency_default,
           -- InvoiceSheet.paymentLink: absolute http(s), no blank, <= 500 chars (Java's UTF-16 length), and java.net.URI
           -- must parse it and find a host. Mirrored here, so every converted link is one the editor accepts when it
           -- prefills it, and a link it accepts is not dropped:
           --   * ASCII: only the characters java.net.URI allows; '[' and ']' only in the query or the fragment;
           --   * any other character is allowed (URI's "other" characters, e.g. "thanh-toán") except the ISO controls
           --     U+0080-U+009F and the Unicode spaces (Zs / Zl / Zp), which URI refuses;
           --   * '%' only as a %XX escape, at most one '#';
           --   * the authority parses as a server: optional user info, then a host — an IPv4 address, a single label, or a
           --     DNS name whose last label starts with a letter (URI gives no host for "pay.123", "999.1.1.1",
           --     "pay_me.example.com" or "exämple.com") — then an optional numeric port (none for "host:abc").
           --   Left out on purpose (rare, never converted): IPv6 literals and ports of 10 or more digits.
           -- An http(s) link is taken as is; a bare domain ("paypal.me/agency", "www.example.com/pay") gets https://.
           l.link_candidate,
           (char_length(l.link_candidate)
                    + char_length(regexp_replace(l.link_candidate, '[^\U00010000-\U0010FFFF]', '', 'g')) <= 500
               AND regexp_replace(l.link_candidate, '[^\u0001-\u007F]|[][]', '', 'g')
                   ~ '^[A-Za-z]+://[A-Za-z0-9._~:/?#@!$&''()*+,;=%-]+$'
               AND l.link_candidate !~ '[\u0080-   -     　]'
               AND substring(l.link_candidate FROM '^[^?#]*') !~ '[][]'
               AND l.link_candidate !~ '%(?![0-9A-Fa-f]{2})'
               AND char_length(l.link_candidate) - char_length(replace(l.link_candidate, '#', '')) <= 1
               AND substring(l.link_candidate FROM '^[A-Za-z]+://(?:[^/?#@]*@)?([^/?#]*)') ~*
                   ('^(0*(25[0-5]|2[0-4][0-9]|1?[0-9]{1,2})(\.0*(25[0-5]|2[0-4][0-9]|1?[0-9]{1,2})){3}'
                    || '|[a-z0-9]([a-z0-9-]*[a-z0-9])?\.?'
                    || '|([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)+[a-z]([a-z0-9-]*[a-z0-9])?\.?)(:0*[0-9]{0,9})?$')
           ) IS TRUE AS link_ok,
           -- InvoiceSheet.currency: at most 8 characters, one line.
           (char_length(c.currency_txt) <= 8 AND strpos(c.currency_txt, E'\n') = 0) IS TRUE AS currency_ok
    FROM cleaned c
    CROSS JOIN LATERAL (
        SELECT CASE WHEN c.link_txt ~* '^https?://' THEN c.link_txt
                    WHEN c.link_txt !~ '^[A-Za-z][A-Za-z0-9+.-]*:'
                         AND c.link_txt ~* '^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*\.[a-z]{2,}([/?#].*)?$'
                        THEN 'https://' || c.link_txt
               END AS link_candidate
    ) l
),
decided AS (
    SELECT k.*,
           CASE WHEN k.title_empty AND k.title_txt IS NOT NULL AND NOT k.title_default THEN k.title_txt END AS new_title,
           CASE WHEN k.due_empty AND k.due_txt IS NOT NULL AND NOT k.due_default THEN k.due_txt END AS new_due_label,
           CASE WHEN k.link_empty AND k.link_ok THEN k.link_candidate END AS new_link,
           CASE WHEN k.name_empty AND k.name_txt IS NOT NULL THEN k.name_txt END AS new_name,
           CASE WHEN k.address_empty AND k.address_txt IS NOT NULL THEN k.address_txt END AS new_address,
           CASE WHEN k.currency_empty AND k.currency_ok THEN k.currency_txt END AS new_currency,
           -- The issuer name: written where empty, or over V79's back-filled default on a row the new app never wrote.
           CASE WHEN k.bs_object AND k.agency_txt IS NOT NULL AND NOT k.agency_default
                     AND (k.issuer_empty
                          OR (NOT k.new_app_row AND (k.bs -> 'issuerName') IS DISTINCT FROM to_jsonb(k.agency_txt)))
                THEN k.agency_txt END AS new_issuer
    FROM checked k
)
UPDATE "Invoice" i
SET title            = COALESCE(d.new_title, i.title),
    "dueDateLabel"   = COALESCE(d.new_due_label, i."dueDateLabel"),
    "paymentLink"    = COALESCE(d.new_link, i."paymentLink"),
    "clientSnapshot" = i."clientSnapshot"
        || jsonb_strip_nulls(jsonb_build_object('name', d.new_name, 'address', d.new_address))
        || jsonb_build_object('legacyConversion', jsonb_build_object(
               'migration', 'V100',
               'fields', to_jsonb(array_remove(ARRAY[
                   CASE WHEN d.new_title IS NOT NULL THEN 'title' END,
                   CASE WHEN d.new_due_label IS NOT NULL THEN 'dueDateLabel' END,
                   CASE WHEN d.new_link IS NOT NULL THEN 'paymentLink' END,
                   CASE WHEN d.new_name IS NOT NULL THEN 'billTo.name' END,
                   CASE WHEN d.new_address IS NOT NULL THEN 'billTo.address' END,
                   CASE WHEN d.new_issuer IS NOT NULL THEN 'issuer.name' END,
                   CASE WHEN d.new_currency IS NOT NULL THEN 'currency' END]::text[], NULL)),
               -- What a written field held before, only when it held something (a blank, a JSON null, V79's issuer name):
               -- the restore puts exactly that back, and removes what was absent.
               'previous', '{}'::jsonb
                   || CASE WHEN d.new_title IS NOT NULL AND d.old_title IS NOT NULL
                           THEN jsonb_build_object('title', d.old_title) ELSE '{}'::jsonb END
                   || CASE WHEN d.new_due_label IS NOT NULL AND d.old_due_label IS NOT NULL
                           THEN jsonb_build_object('dueDateLabel', d.old_due_label) ELSE '{}'::jsonb END
                   || CASE WHEN d.new_link IS NOT NULL AND d.old_link IS NOT NULL
                           THEN jsonb_build_object('paymentLink', d.old_link) ELSE '{}'::jsonb END
                   || CASE WHEN d.new_name IS NOT NULL AND d.cs ? 'name'
                           THEN jsonb_build_object('billTo.name', d.cs -> 'name') ELSE '{}'::jsonb END
                   || CASE WHEN d.new_address IS NOT NULL AND d.cs ? 'address'
                           THEN jsonb_build_object('billTo.address', d.cs -> 'address') ELSE '{}'::jsonb END
                   || CASE WHEN d.new_issuer IS NOT NULL AND d.bs ? 'issuerName'
                           THEN jsonb_build_object('issuer.name', d.bs -> 'issuerName') ELSE '{}'::jsonb END
                   || CASE WHEN d.new_currency IS NOT NULL AND d.bs ? 'currency'
                           THEN jsonb_build_object('currency', d.bs -> 'currency') ELSE '{}'::jsonb END)),
    "billingSnapshot" = CASE WHEN d.new_issuer IS NOT NULL OR d.new_currency IS NOT NULL
        THEN i."billingSnapshot" || jsonb_strip_nulls(jsonb_build_object('issuerName', d.new_issuer,
                                                                         'currency', d.new_currency))
        ELSE i."billingSnapshot" END
FROM decided d
WHERE i.id = d.id
  AND (d.new_title IS NOT NULL OR d.new_due_label IS NOT NULL OR d.new_link IS NOT NULL OR d.new_name IS NOT NULL
       OR d.new_address IS NOT NULL OR d.new_issuer IS NOT NULL OR d.new_currency IS NOT NULL);

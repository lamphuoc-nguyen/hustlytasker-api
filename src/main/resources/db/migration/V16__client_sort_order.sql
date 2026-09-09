-- CRM drag-and-drop reorder of root clients — the Client list page can now let an admin drag a root
-- client to a new position. There is no existing column to persist that in: id order is creation order,
-- not a display preference. Default 0 for every existing row is deliberate — with every row tied, the
-- read side's ORDER BY "sortOrder" ASC, id ASC falls back to plain id order, i.e. exactly today's
-- behavior, until an admin actually drags something.
ALTER TABLE "Client" ADD COLUMN "sortOrder" integer DEFAULT 0 NOT NULL;

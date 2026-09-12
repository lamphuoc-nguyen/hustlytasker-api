-- CRM share-link dialog "Receive requests" switch — an admin can stop a client from submitting new task
-- requests through their portal without revoking the link (they can still see their work, files and
-- invoices). Default true for every existing row is deliberate: today every client can submit, so
-- nothing changes until an admin actually flips the switch off.
ALTER TABLE "Client" ADD COLUMN "acceptsRequests" boolean DEFAULT true NOT NULL;

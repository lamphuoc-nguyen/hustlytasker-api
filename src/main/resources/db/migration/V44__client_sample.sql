-- Velox "Project with sample deliverables" (VX-E03): the agency may start from a ready-made example brand
-- (a campaign, two folders, media / document / parent tasks). Set on the example's ROOT client only, so it can be
-- labelled "Sample" and left out of the getting-started checklist; everything under it is ordinary data.
ALTER TABLE "Client" ADD COLUMN "isSample" boolean NOT NULL DEFAULT false;

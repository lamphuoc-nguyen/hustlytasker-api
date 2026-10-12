// Velox client portal "deliverable grid" (2026-09-20): the one question `portal` asks `review` that needs more than
// its read-only entity/repository access — a signed Mux poster token is minted by `review.media`, which stays internal.
// `review` implements ClientDeliverableQuery; `portal` depends on this interface only. `review` never reads `portal`,
// so the edge is one-way.
//
// Status automation v2 W5-D (2026-10-07): a second port on the same edge — PortalClientMessages. The portal's decisions
// (Approve / Request changes) confirm to the client through review's client messages, so the "who gets a client message"
// rule (contacts, subscribers, contact wins) lives in one place; `review` implements it, `portal` calls it after commit.
@org.springframework.modulith.NamedInterface("portal")
package xyz.hustlytasker.review.portal;

// Velox client portal "deliverable grid" (2026-09-20): the one question `portal` asks `review` that needs more than
// its read-only entity/repository access — a signed Mux poster token is minted by `review.media`, which stays internal.
// `review` implements ClientDeliverableQuery; `portal` depends on this interface only. `review` never reads `portal`,
// so the edge is one-way.
@org.springframework.modulith.NamedInterface("portal")
package xyz.hustlytasker.review.portal;

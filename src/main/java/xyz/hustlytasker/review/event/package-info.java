// Status automation v2 W5-A: the review module's events, opened as a NamedInterface so a module that depends on `review`
// (portal, or a client-message module) can listen to the client-relevant moments — TaskSentToClientEvent (one per send) and
// ClientDecisionEvent (the client's Request changes / Approve on /r/, and the T2 reopen). Opening a package adds no edge by
// itself; `review` still depends on nothing that would listen.
@org.springframework.modulith.NamedInterface("event")
package xyz.hustlytasker.review.event;

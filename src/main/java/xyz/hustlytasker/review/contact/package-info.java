// Status automation v2 W5-C (2026-10-04) — the one thing `crm` (contact directory + personal invite links) asks `review`:
// open the task's client link for a known contact (a guest session under the contact's name + email, no PIN, no typed
// identity) and end such sessions when the invite is revoked. `review` owns GuestSession and ShareLinkUnlock (rule A1
// of F05: only the owner writes its tables), so the write stays here behind this port. `review` never depends on `crm`
// (crm -> portal -> review already exists), so the edge is one-way.
@org.springframework.modulith.NamedInterface("contact")
package xyz.hustlytasker.review.contact;

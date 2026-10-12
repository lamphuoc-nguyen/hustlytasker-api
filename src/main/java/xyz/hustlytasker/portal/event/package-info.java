// Status automation v2 W5-A: the portal's events, opened as a NamedInterface so a module that depends on `portal` can listen
// to the client's portal decisions (PortalDecisionNotificationEvent — who the client was, what they decided, where the task
// went) for the client messages. Opening a package adds no edge by itself.
@org.springframework.modulith.NamedInterface("event")
package xyz.hustlytasker.portal.event;

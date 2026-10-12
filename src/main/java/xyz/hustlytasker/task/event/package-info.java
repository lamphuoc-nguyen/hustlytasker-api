// Status automation v2 W5-A: the task's own moments other modules react to after commit — a task completed on any path
// (TaskCompletedEvent), a fix confirmed on any path (TaskFixConfirmedEvent). Opened as a NamedInterface so the client-message
// listeners (W5-D) can live in any module that already depends on `task` (review, portal, crm...) — opening a package adds
// no edge by itself. `review` publishes these too (its Confirm fix done / T3 / confirm Hoàn tất paths): review → task
// already exists, so no cycle.
@org.springframework.modulith.NamedInterface("event")
package xyz.hustlytasker.task.event;

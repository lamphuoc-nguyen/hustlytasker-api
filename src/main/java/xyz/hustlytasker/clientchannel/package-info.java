// Client channels — status automation v2 W5-C (owner decision 2026-10-04, "client notifications, Timeliner-style"):
// how a message reaches a CLIENT — a person outside the agency with no account — through Email, WhatsApp (Meta WhatsApp
// Cloud API) or Slack (the client's own incoming webhook). One entry point (`api.ClientMessenger`), one delivery log
// that is also the dedupe (at most one message per person per channel per event), English client copy only.
//
// WHY A MODULE OF ITS OWN, NOT `notification`: `notification` is the staff side — rows keyed by `User.id`, preferences,
// digests, quiet hours — and its package-info pins it to a short whitelist (no `billing`, no `task`). Client messages
// have none of that (no user id, no preference row, no digest) and need three things it does not: the agency brand
// (`billing::service`, the white-label sender), the client labels (`task::util`) and two outbound HTTP adapters.
//
// WHO CALLS IN, AND WHY NOTHING HERE CALLS OUT TO THEM: `crm` (contacts + invites: it sends INVITE and implements
// `api.ClientRecipientDirectory`) and `review` (W5-D: the section-11 client messages). Both depend on `clientchannel::api`;
// this module depends on neither — `crm` already reaches `review` through `portal`, so the directory question
// ("who are this task's invited contacts?") is declared HERE and answered by `crm` (the `ClientLinkLookup` /
// `MonthlyRankQuery` shape), which lets `review` ask it without a `review -> crm` edge (that edge would close
// review -> crm -> portal -> review).
//
// THIS MODULE OWNS ONE TABLE: ClientMessageDelivery (V73).
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                // EmailService + MailBrand: the existing Resend path and its mock (app.email.mock / EMAIL_MOCK).
                "auth::service",
                // AgencyBrandService: who a message speaks for, and the white-label sender name.
                "billing::service",
                // TaskStatusCatalog: the client labels a message may print (anything else is dropped).
                "task::util",
                "common::entity"
        }
)
package xyz.hustlytasker.clientchannel;

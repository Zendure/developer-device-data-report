# Independent integration tokens (proposal)

Home Assistant and a dashboard should be able to use the same account while the owner stays signed in on the phone. A password login can displace the app session ([Zendure-HA #1263](https://github.com/Zendure/Zendure-HA/issues/1263#issuecomment-4283658580)). One use case is checking and restoring Home Energy Management System (HEMS) membership across restarts ([Zendure-HA #1891](https://github.com/Zendure/Zendure-HA/pull/1891)).

This is an offline example for the API provider. The proposed permissions require server support. It makes no requests and leaves the existing developer MQTT flow unchanged.

## Consent and access

1. The signed-in owner approves each installation separately in Zendure. Show the installation name, system, devices, permissions and expiry. Default to device reads. Never ask the integration for an app password.
2. Issue a separate grant for each approval. One grant can cover several selected devices. Deliver its opaque bearer once through an authenticated channel. Keep mobile sessions separate from these grants.
3. The API selects the required permission and checks the token against the receiving API, system, device and current owner rights on every request. Filter list results per device. A serial number, Cloud Key or MQTT credential alone confers no new rights here.
4. The owner can revoke one grant by its public ID. Other grants and phone sessions continue. Stop on expiry or revocation and request fresh approval if needed. Never fall back to app login.

| Illustrative permission | Allowed operation |
| --- | --- |
| DEVICE_READ | Read selected device telemetry |
| HEMS_READ | Read membership and active plan identity for the selected system and devices |
| HEMS_SCHEDULE_READ | Read the current ZENKI decision schedule for a fully authorised home |
| HEMS_MEMBERSHIP_CHANGE | Join or leave the approved system with a selected device. Requires separate consent and continuing HEMS_READ access |

Membership access excludes plan edits, power commands and schedule changes. Check ownership of the target system and device independently of current membership so a detached device can return. Verify the result with a fresh read, including after a lost reply. For temporary changes the provider should guarantee restoration on timeout even if the client disappears. Revoking a token cannot undo a completed change.

## Read-only ZENKI schedule

Could Zendure expose the decisions shown in the app through an independent grant? A dashboard needs to distinguish a plan from a tariff window, a manual profile and measured power. A useful response would identify the system, its current revision, the time of generation, the validity deadline and the ordered decisions. Each decision would carry a start and exclusive end with UTC offsets, an action (charge, hold or discharge) and, only when available, an AC power target or a charge limit. A system target should stay system-wide unless the provider explicitly assigns individual devices.

A schedule can reveal household activity. Use `permitsSchedule` against the complete provider-owned device set associated with that revision, never a list from the client. Require the separate opt-in at consent and check current access for every member. The basic device and HEMS permissions alone cannot read this schedule. A change of membership requires fresh approval. This example assumes a complete, stable provider snapshot and a system-wide plan.

Return a new revision when replacing or withdrawing a plan. Consumers should replace the whole view, clear expired or revoked decisions, and treat gaps as unknown. The example defines a proposed permission only. It does not retrieve schedules, provide an endpoint or assume that a forecast is a command.

## Run the policy checks

From this directory with a JDK (Java 8 or later), run

```sh
javac IntegrationTokens.java IntegrationTokensTest.java
java IntegrationTokensTest
```

The example keeps only token digests and grant metadata in memory. The one-hour lifetime is illustrative. The public ID identifies a grant. Anyone holding the bearer can use it within its scope.

A deployed service needs authenticated consent, secure storage, consistent revocation across servers and a check at the point of mutation. Revoke affected grants on account removal or ownership transfer. Use TLS and the Authorization header, keep tokens out of logs and URLs, and follow [OAuth security best practices](https://www.rfc-editor.org/rfc/rfc9700.html) for the actual grant and renewal flow. The example implements only the authorization policy.

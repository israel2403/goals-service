# Goals service

Goals service consumes `identity.users`, `recording.contributions` and
`review.verdicts` as Kafka group `goals`. PostgreSQL stores only the identity
fields needed for eligibility and local dates. An event and its processed ID
commit together before the consumer commits the offset. The outbox relay
publishes `NotificationRequested` to `notifications.requested` using the user ID
as the key. Retries keep the same event ID and deduplication key.

## What the events can tell us

| Rule | Calculation |
| --- | --- |
| C1, C2 | Progress counts server-accepted submissions on their local submission date. For C1 the 18:00 check uses half the combined target, with each kind capped at its own target. Yesterday's goal requires meeting both targets. |
| C3 | Approximation based on the last server-observed save or the account creation date if no save was observed. `ContributionAnnounced` is emitted when recording-service first persists a synced draft, which can be later than its save on the phone. |
| C4 | Approximation for server-visible drafts with no submission after 24 hours. The server cannot see drafts still entirely on the phone, or tell that the phone attempted a sync. |
| C5 | A correction is queued immediately for an active contributor, including in quiet hours. If the identity snapshot has yet to arrive, the service waits for it. Current verdict events omit the expression text, so the message names the take and links to the contribution. |
| S1, S2 | Age of the shared queue from accepted submission to review closure or deletion. Current events carry no specialist assignment, so each eligible specialist sees the same queue. |
| S3 | Credit goes to the specialist who gave the third distinct verdict, correct or incorrect, on that verdict's Mexico City date. A later correction does not award credit again. Deletes retract the credit, matching review-service visibility. |

An offline-save signal with the original save time, plus a synchronized queue
snapshot or upload outcome, would make C3 and C4 exact. The current identity
snapshots omit a time zone, so Mexico City is used by default. If snapshots
later include `timeZone`, reminder scheduling and contributor dates will use it.
Validation dates follow review-service's Mexico City convention. The replay
requires retained recording and review events, including the verdict backfill
for reviews that predate the outbox. If historical verdicts share a timestamp
and their original order was lost, the backfill's record order is the tie-breaker.
A completion event carrying the completing specialist would resolve that ambiguity.

C1–C4 and S1–S3 are evaluated every 15 minutes by default. Defaults live in
`goal_settings`. Quiet hours are 21:00 to 08:00 local time. All reminders,
including C5, are deduplicated per rule, user, and local date. Scheduled
reminders go to active users only. Notification-service handles opt-out for
the scheduled reminders.

## API and configuration

`GET /api/v1/goals/me` accepts an identity-service bearer token for an active
contributor or specialist. The JSON:API resource has `contributor` and/or
`specialist` attributes based on the caller's roles, with `words` and `phrases`
containing `done` and `target`. Top-level `meta` includes `date` and `timeZone`.

Set `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` and
`SPRING_DATASOURCE_PASSWORD` for PostgreSQL. Flyway creates the `goals_service`
schema. The consumer takes `GOALS_KAFKA_BOOTSTRAP`, `GOALS_KAFKA_USERNAME`,
`GOALS_KAFKA_PASSWORD` and `GOALS_KAFKA_CA_PATH` for SASL_SSL SCRAM-SHA-512 with
PEM trust. Set `GOALS_KAFKA_ENABLED=false` to disable consumption and
`GOALS_KAFKA_PUBLISH_ENABLED=true` to enable the relay. Override the 15-minute
delay with `GOALS_REMINDERS_INTERVAL` and signing keys with `IDENTITY_JWKS_URI`.

Logs are ECS JSON with `request.id` from the validated `X-Request-Id` header.
Set `LOG_ENVIRONMENT` to the deployment environment and `LOG_FORMAT=` for
plain text locally.

Run `./gradlew test` with Docker available for the PostgreSQL and Kafka
integration tests. `./gradlew bootJar` produces `build/libs/goals-service.jar`.

`GET /api/v1/goals/admin-summary` requires an ADMIN token. It returns the current
Mexico City reporting date, active contributor C3 cases with days since their
last observed save, active specialist S2 cases with overdue counts and oldest age
in hours, and totals for both lists. S2 uses the shared review queue.

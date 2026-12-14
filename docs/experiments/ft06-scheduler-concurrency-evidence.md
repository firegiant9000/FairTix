# FT06: scheduled-job concurrency evidence

Base 52142940 (branch docs/ft06-scheduler-concurrency-evidence). Paths are under `backend/src/` unless noted. Scope: map each job's documented single-run behaviour to named tests; flag gaps only.

## ShedLock provider configuration

- `LockProvider` bean: `main/java/com/fairtix/config/SchedulerLockConfig.java:42-48` (`JdbcTemplateLockProvider`, `.usingDbTime()` at line 46). `@EnableSchedulerLock(defaultLockAtMostFor = "PT10M", order = HIGHEST_PRECEDENCE)` at line 38; whole config is `@ConditionalOnProperty fairtix.scheduling.lock.enabled` (default on, line 39).
- Table: `main/resources/db/migration/V58__create_shedlock.sql:10` (`CREATE TABLE shedlock`); header comment at lines 1-5 states DB-clock UTC times.
- Test suites turn the advice off: `test/resources/application.properties:29`. Only `MultiInstanceIT` turns it on.

## Job table

Docs column: the shared claim is `SchedulerLockConfig.java:14-26` (lock design, which jobs may run more often) and `README.md:295-306` (every job takes a ShedLock row; two-instance test). "Per-job" lists any extra job-specific note.

| Lock name | atMost / atLeast | Annotation | Does | Documented single-run behaviour | Concurrency test |
|---|---|---|---|---|---|
| queueAdmission | PT2M / `${queue.admission.lock-at-least-for:PT28S}` | `queue/scheduler/QueueAdmissionScheduler.java:76` | admits waiting users per event | per-job: same file `:70-72` (cluster admits at most ~7% faster); `application.properties:50`; README:295-306 | `MultiInstanceIT#admissionJob_runsOncePerTickAcrossTwoInstances` (`test/.../support/MultiInstanceIT.java:99-111`) |
| expireActiveHolds | PT2M / PT5S | `inventory/scheduler/HoldExpirationScheduler.java:104` | expires ACTIVE seat holds | per-job: `:84` (conditional update re-check); shared docs | Lock itself: none (only `MultiInstanceIT#lockAdvice_wrapsTheJobsTransaction`, `:117-127`, an advisor-order check on this bean). Row-level race vs confirm: `ActiveHoldSweepStaleReadIT#confirmInFlightWhenTheSweepUpdates_sweepWaitsThenSkips` (`test/.../inventory/ActiveHoldSweepStaleReadIT.java:105`), `#confirmCommittedAfterTheSweepReadTheHold_keepsHoldConfirmedAndSeatBooked` (`:170`). These race the sweep against a confirm, not against a second sweep. |
| expireConfirmedHolds | PT2M / PT5S | `HoldExpirationScheduler.java:181` | expires CONFIRMED holds after grace | per-job: `:173`; shared docs | `ConfirmedHoldSweepStaleReadIT#extensionCommittedAfterTheSweepReadTheHold_keepsHoldAndSeat` (`ConfirmedHoldSweepStaleReadIT.java:71`); sweep vs extension only |
| queueAdmissionExpiry | PT2M / PT5S | `queue/scheduler/QueueExpirationScheduler.java:28` | expires stale admissions | shared docs (`SchedulerLockConfig.java:24-26`) | uncovered |
| holdAutoRelease | PT5M / PT10S | `holds/scheduler/HoldReleaseScheduler.java:36` | auto-releases event holds | shared docs (README:296) | uncovered |
| transferRequestExpiry | PT5M / PT10S | `tickets/application/TransferService.java:314` | expires stale transfer requests | shared docs (`SchedulerLockConfig.java:24-26`) | uncovered |
| behaviorAnalysisSweep | PT15M / PT4M | `fraud/scheduler/BehaviorAnalysisSweepScheduler.java:35` | fraud behaviour sweep | shared docs (`SchedulerLockConfig.java:22`, README:298) | uncovered |
| riskScoreDecay | PT1H / PT10M | `fraud/application/RiskScoringService.java:119` | daily risk-score decay | shared docs (daily jobs) | uncovered |
| planCreditReset | PT1H / PT10M | `organizations/scheduler/PlanCreditResetScheduler.java:37` | daily plan credit reset | shared docs (daily jobs) | uncovered |
| onlinePaymentIntentRetention | PT1H / PT10M | `payments/scheduler/OnlinePaymentIntentRetentionScheduler.java:67` | deletes old payment-intent rows | shared docs (daily jobs) | uncovered |
| taxThresholdAlert | PT1H / PT10M | `reports/scheduler/TaxThresholdAlertScheduler.java:59` | daily tax-threshold alert | per-job: `:29` ("emitted at most once") plus shared docs | uncovered |
| verificationTokenCleanup | PT55M / PT50M | `auth/scheduler/VerificationTokenCleanupScheduler.java:36` | deletes expired verification tokens | shared docs (token cleanup, README:298) | uncovered |

12 jobs, 12 distinct lock names. The `queueAdmission` annotation spans two lines (`QueueAdmissionScheduler.java:76-77`); its lockAtLeastFor is the property `queue.admission.lock-at-least-for`, default PT28S (matches `loadtest/README.md:61`).

## What SchedulerLockCoverageTest proves

`test/java/com/fairtix/config/SchedulerLockCoverageTest.java:23` reflects over classes and asserts every `@Scheduled` method has a `@SchedulerLock` with a unique name (`:56-57`). It proves annotations exist. It is not concurrency evidence and is not counted above.

## Uncovered

- No two-instance or lock-held test for 11 of 12 jobs: queueAdmissionExpiry, holdAutoRelease, transferRequestExpiry, behaviorAnalysisSweep, riskScoreDecay, planCreditReset, onlinePaymentIntentRetention, taxThresholdAlert, verificationTokenCleanup, expireActiveHolds, expireConfirmedHolds.
- Only `queueAdmission` has a runtime single-run test (one tick, two instances).
- Nothing tests `lockAtMostFor` expiry after an instance dies mid-run, or that `lockAtLeastFor` suppresses a second run within the window.
- Nothing asserts `usingDbTime()` effect (clock skew); only the config comment documents it.
- The per-job claims for hold, queue-expiry and transfer sweeps ("safe to run more often", `SchedulerLockConfig.java:24-26`) are covered for holds only by the sweep-vs-confirm ITs, not by two sweeps running together; queueAdmissionExpiry and transferRequestExpiry have no re-check test found.
- README:295 says "tested with two instances in one JVM": `MultiInstanceIT` pre-seeds the `queueAdmission` row (`:76-80`) to avoid the first-insert path, so the first-ever-run race is unexercised.

## Not verified

- Per-job "what it does" is from names and nearby comments, not a full read of each job body.
- Test search was by Grep for scheduler class names and concurrency keywords in `*IT`/job-named tests; a test calling a job through another path could be missed.
- Run locally against this checkout with Docker: gate `SchedulerLockCoverageTest,RecaptchaServiceTest` passed (14 tests, 0 failures, exit 0); `MultiInstanceIT` ran 3 tests, 0 failures, but its standalone `verify` run exits 1 on the JaCoCo coverage check (expected when only one IT runs).
- The two `*SweepStaleReadIT` classes were not executed.
- `CLAUDE.md` says Boot 4.1.3; the pom pins 4.2.0 (not re-checked here).

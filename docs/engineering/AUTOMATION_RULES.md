# Encrypted automation-rule storage

P7-1 implements storage and models only. Scheduling, event observation and action execution are separate follow-up tasks; saving a definition runs nothing.

The existing SQLCipher database has an additive v3-to-v4 Room migration. It adds automation_rules and automation_runs without altering memory, conversation or audit rows. Versioned core models cover schedule/battery/Wi-Fi/Bluetooth/calendar/PDF/voice/manual triggers, conditions, action arguments, permission requirements, quiet hours/time zone, cooldown, execution limit and expiration. Typed definitions are serialized with defaults so a schedule's time zone stays explicit. Indexed columns hold lifecycle and claim limits.

New and edited rules are always disabled. Activation changes the revision. A unique instance ID distinguishes a deleted/recreated rule from earlier work with the same rule ID/revision. Writes compare the expected instance/revision; stale updates and claims fail. Immutable serialized snapshots are validated before persistence. Credential fields, invalid schedules/local document trees and excessive argument sizes/depth are rejected.

A claim atomically checks instance/revision, enabled state, creation/expiration, cooldown (including backwards wall-clock protection), execution limit and a unique occurrence key, then records one RUNNING history row and increments the attempt count. Concurrent duplicate occurrences create one claim. Counts include attempts that fail or need user input, preventing unlimited retry loops. Updating a definition preserves counts/history and requires explicit reactivation.

RUNNING and NEEDS_USER may finish once; terminal outcomes cannot be overwritten. History contains only status codes and bounded occurrence IDs, never free-form action output. Deleting a rule cascades its run history. The store allows at most 50 rules and 10000 claims per rule, so lifetime deduplication records remain bounded without discarding old occurrence keys.

Private Mode checks run inside the settings write lease, before every rule/history mutation or claim. A mode transition is serialized with in-flight database transactions. Management reads do not start work. Runtime permission, condition, quiet-hours and capability/authorization checks must run again before each action; stored permissions and a rule definition are never approval for a sensitive action.

Verification passed: core policy tests (including excessive argument size/depth), core/memory lint and app/test builds. Initial device migration/claim suite passed 4/4 in 8.481 s. Final production Hilt/storage/privacy/persistence suite passed 8/8 in 10.385 s, covering encrypted v1/v2/v3→v4 preservation, claim concurrency/limits/revisions/instances, cascade deletion and no private mutations. Schema v4 is exported. Full combined regression was 55/55 before v4; the v4 upgrade has targeted storage/privacy/persistence coverage.

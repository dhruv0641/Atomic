# Memory correction, deletion and privacy policies

## Corrections and trust

Exact content duplicates reuse a local active record rather than adding another
key. Matching uses SQLite lower/trim comparison; it does not merge paraphrases.
Writes through the repository serialize duplicate checks and replacements.

Explicit manual/voice corrections keep the existing ID and key, replace the
authoritative content, mark it user-confirmed and invalidate its embedding model
version. Editing to another record's key is rejected. Clear preferred-field
statements use a stable preferred_<field> key; "Update my preferred language to
Gujarati" follows that same key. Arbitrary semantic contradictions across
unrelated keys require user review.

Assistant-inferred contradictions cannot replace existing facts. New inferred
records are unverified, confidence 0.4, expire in seven days, and are excluded from
automatic retrieval (minimum confidence 0.5). Identical inferred writes preserve
the trusted existing record. The remember tool is restricted by its contract to
explicit requests, and exposes all memory categories.

## Retention and management

Memory UI provides search, category filtering, source attribution, editing,
pinning, confirmed deletion/wipe, export, suggested-learning and retention
preferences. Retention choices apply to future writes: until deleted, 30 or 90
days. Existing expiration remains visible and unchanged. Expired records are
excluded from recall and remain available for review/deletion in management UI.
Automatic scheduled physical purging is not implemented in this phase.

Exports scrub keys/content, omit source references/embedding identifiers and
redact sensitive/unknown-sensitivity content. Private Mode disables export and
clears any previous export when the mode changes.

## Deletion

Production repository deletion runs memory/history/audit changes in one Room
transaction. Matching source text/key copies are removed from history and legacy
audit summaries; new audit messages omit content and keys. Query matching is
literal; percent/underscore cannot turn a forget request into a wildcard delete.
"Forget what I told you yesterday" resolves local calendar boundaries to fixed
timestamps during preparation, binding confirmation to that date range.

The memory module currently has three persistent tables: memory items,
conversation history and audit logs. There are no stored summaries, vector
indexes or sync queues. Feature-hashed retrieval vectors are query-local and
discarded. Deletion rollback and preservation of unrelated history are tested.

## Private Mode

A reentrant coroutine-scoped write lease serializes settings transitions with
memory/history/access timestamp writes and production audit writes. Nested
audit logging shares the lease. All audit categories are suppressed in Private
Mode. Explicit user erasure remains available.

Provider HTTP and WebSocket handshakes and MCP use a settings-aware interceptor.
Entering Private Mode cancels active HTTP calls; provider send methods recheck
settings before sending audio/text/tool output. Cloud sessions are rejected.
Voice mode transitions end sessions, clear transcript/resumption/context data,
invalidate task authorization and clear task/router presentation state with
generation fencing against late task updates.

Private speech recognition disables system/network fallback. If an on-device
model is absent, recognition fails closed. TTS selects a voice declaring no
network requirement, and skips speech if none is available. Private Mode
conversations use only available local capabilities; this phase adds no local
generative model or synchronization service.

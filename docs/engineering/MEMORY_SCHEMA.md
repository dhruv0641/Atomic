# Personal memory schema v3

The encrypted Room database now uses schema version 3. SQLCipher and the existing
Keystore-protected passphrase remain unchanged. Production opens register both
`MIGRATION_1_2` and `MIGRATION_2_3`; no destructive fallback is configured.

## Compatibility

The v2-to-v3 migration only adds columns to `memory_items`. It preserves IDs,
keys, content, categories, sources, pins, timestamps, the unique key index,
conversation history, and audit rows. Legacy categories (Preference, Contact
Alias, Routine, Fact, Note) remain readable and selectable.

The additional categories are Working, Episodic, Semantic, Profile, Relationship,
Task, Procedural, Habit, Document, and Cross-device. A category describes stored
content; selecting Working does not by itself create transient storage, and
selecting Cross-device does not enable synchronization.

## Metadata defaults

| Field | Migrated/new-row default |
|---|---|
| Owner | `local` (current single-user installation) |
| Source reference | null |
| Confidence | 1.0 |
| Importance | 0.5 |
| Sensitivity | `PRIVATE` |
| Retention policy | `UNTIL_DELETED` |
| Expiration | null |
| Verification status | `UNVERIFIED` |
| Embedding model version | null |
| Synchronization status | `LOCAL_ONLY` |
| Deletion status | `ACTIVE` |

Existing source and creation/update/access timestamps continue to be used.
Defaults do not imply user verification or permission to synchronize. Saving an
existing key preserves its metadata; editing and pinning use entity copies.

The generated Room schema is tracked under
`memory/schemas/com.friday.assistant.memory.FridayDatabase/3.json`. Earlier
versions did not export schemas. The instrumented migration test therefore uses
a frozen, independently declared v2 SQL schema and lets Room validate the migrated
database against its generated v3 schema.

## Verification and remaining work

`MemorySchemaMigrationInstrumentedTest` covers encrypted v2-to-v3 migration,
legacy rows and defaults, history/audit continuity, unique keys, and persistence
of all ten additional categories with non-default metadata after reopening.
`Phase5MemoryPrivateModeInstrumentedTest` covers the encrypted v1-to-v3 chain.
`MemoryRepositoryTest` covers metadata preservation when updating a key.

This is the P5-1 storage foundation. P5-2 lexical hybrid retrieval is described in
`MEMORY_RETRIEVAL.md`. Trained semantic embeddings remain deferred. Further
correction/expiration policies (P5-3), deletion propagation (P5-4), full Private
Mode isolation (P5-5), and management UI refinements (P5-6) remain separate work.

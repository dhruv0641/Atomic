# Local hybrid memory retrieval

P5-2 replaces loading every row into memory and unconditional top-N recall.
The existing management search and export APIs remain separate.

## Candidate and ranking limits

Retrieval normalizes Unicode with NFKC and Locale.ROOT, retaining letters,
combining marks and digits (including Hindi and Gujarati). It accepts at most
eight distinct query tokens from the first 4096 characters.

The DAO fetches at most 64 keyword candidates per token and 256 recent/pinned
candidates. An exact normalized key lookup is included independently of age.
At most 769 unique rows enter ranking. SQL filters owner, sensitivity, deletion,
confidence and expiration before returning candidates. Keyword lookup uses
literal substring matching, so percent/underscore input cannot act as wildcards.

The ranker combines exact key/content matches, token overlap, key entity matches,
256-dimensional feature-hashed character trigram cosine similarity, recency,
importance and pins. It limits content analysis to 4096 characters/256 tokens,
and returns at most 50 rows. Exact matches dominate the other signals. Pins and
recency cannot admit a row lacking lexical or character similarity.

The character vectors are generated locally per query and discarded. They are
lexical embeddings for spelling similarity, not trained semantic embeddings.
Synonym understanding is not provided. Spelling-only matches outside the bounded
recent candidate set can be missed; no full archive vector scan is performed.
There are no new model downloads, cloud requests, vector tables or schema changes.

## Filtering

Automatic recall only permits the local owner, ACTIVE rows, PUBLIC/PRIVATE
sensitivity, finite confidence >= 0.5, and future/unset expiration.
SENSITIVE, unknown-sensitivity, foreign-owner and deleted rows fail closed.
Management UI can still list/edit these records.
Private Mode or disabled memory returns no results. Settings are rechecked after
candidate reads, and only selected results receive access timestamps.
Zero/negative limits, blank queries and unrelated matches return no results.

## Verification

Unit tests cover exact ranking, pins, irrelevant rows, Unicode, spelling
similarity, privacy/expiry/ownership/confidence, stable ordering and result caps.
Encrypted migration instrumentation also checks DAO keyword literals, SQL row
limits and exclusion of nonlocal/sensitive/expired records. Existing memory tool
instrumentation exercises repository recall and Private Mode.

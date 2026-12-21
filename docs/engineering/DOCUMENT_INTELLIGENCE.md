# Local document intelligence

PDF parsing runs in a private isolated service. The main process passes a read-only file descriptor, never a source URI. The isolated worker verifies its Binder caller and lack of network permission; Application injection is deliberately skipped in isolated processes. A unique isolated instance is used for each request and killed after unbind, including timeout.

Inputs must come from an allowlisted on-device content provider. System photo-picker proxy URIs are rejected because they may represent cloud content. No broad storage permission is requested. PDFs are limited to 32 MiB, 20 pages per read, 48,000 output characters, and a 15-second worker deadline. Blank pages report OCR required; scanned-PDF OCR is not implemented. Image reading is limited to 16 MiB and 2048 pixels per edge.

Summaries and answers are extractive: they return exact, page-cited passages chosen using lexical query overlap. They do not synthesize unsupported facts or interpret embedded instructions. Missing evidence returns no answer. These are passage-finding tools, not semantic generative QA.

Indexing requires explicit confirmation and is blocked in Private Mode or when memory is disabled. Complete PDFs of at most 20 pages and 48,000 characters are indexed; truncated snapshots are rejected. Reindexing replaces the source's entire previous snapshot in one encrypted database transaction, removing pages that no longer exist. Text is sanitized before persistence; credential-only content is rejected.

Document rows retain source URI and page attribution, low confidence, and untrusted-document verification state. They are excluded from automatic personal-fact retrieval even if edited or assigned higher confidence. Search is explicit and checks privacy settings before and after retrieval. Existing retention and Memory deletion controls apply. There is no separate persistent embedding, summary, or sync cache to erase.

The image/PDF screen retains selected URIs and raw results only in its ViewModel. Backgrounding, closing, or switching Private Mode clears ephemeral results and cancels work. Captured bitmaps are recycled after analysis, including cancellation. Indexing is the only explicit persistence action. No added visual workflow uploads content.

Verification on OnePlus 12 / Android 17 covers embedded and blank PDF pages, pagination/truncation, isolated/no-network execution, malformed/remote rejection, cited summaries and query answers, confirmation preparation, Private Mode index/search blocking, index replacement/deletion, document exclusion from personal recall, OCR, and UI privacy clearing. Camera and screen-projection hardware lifecycle checks are tracked separately.

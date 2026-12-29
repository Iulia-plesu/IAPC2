# EduPulse AI platform: RAG (Epic 1) and MCP (Epic 2)

Maven multi-module project: Spring Boot 4.0.7, Spring Cloud 2025.1.2, Spring AI 2.0.0, Java 21, PostgreSQL + pgvector, Ollama (embeddings).
Modules: `eureka-server`, `api-gateway`, `ingest-static` (Epic 1, Story 1), `retrieval-post` (knowledge search with citations), `mcp-kb-server` (Epic 2, Story 1, Task 1), and placeholders `ingest-dynamic` and `retrieval-pre` for the next stories.

* **Epic 1, Story 1**: static PDF ingestion, updates, deletes and manifest. Everything below, up to the Epic 2 section.
* **Epic 2, Story 1, Task 1**: the MCP tool `search_knowledge`. See [Epic 2: MCP](#epic-2-mcp-story-1-task-1-the-search_knowledge-tool).

## What Task 1 does

```
PDF in ./resources  ->  page text (PDFBox)  ->  cleaning  ->  structure-aware chunks (with overlap)
                    ->  embedding (Ollama nomic-embed-text, 768 dims)  ->  pgvector table `vector_store`
```

* **doc_id**: `doc-` + first 16 hex chars of SHA-256 of the lower-cased file path inside `resources/`. Stays the same when the content changes (needed for Task 2).
* **checksum**: SHA-256 of the file bytes.
* **Metadata on every chunk**: `doc_id`, `version` (starts at 1 and increments on updates), `source`, `page`, `chunk_index`, `checksum`, plus `embedding_model` and `section`.
* **Chunk id**: deterministic UUID from `doc_id + checksum + chunk_index`; storing a chunk twice overwrites it.
* **Re-run of the same file**: skipped (`SKIPPED_UNCHANGED`), no duplicates.
* **Same path, different content**: detected by SHA-256 checksum, then ingested as the next document version. New chunks and removal of old chunks run in one PostgreSQL transaction.
* **Failed update**: the transaction rolls back, leaving the previous version intact; queries see the old or new version, never a partial mixture or empty replacement.
* **Failure while storing a new document**: the same transaction rolls back, so nothing is stored and a half-stored document can never be mistaken for a complete one (not even after a crash).
* **Two writers of the same document** (startup scan and a REST call, or two instances): a PostgreSQL advisory lock per `doc_id` makes them run one after the other.
* **A bad file never stops a scan**: logged and reported as `FAILED`.
* **Path safety**: only PDFs inside the resources folder are accepted.

### Chunking rules
* Size and overlap are approximate tokens (1 token ~ 4 characters). `size >= 100`, `0 <= overlap <= size/2`; invalid values stop the service at startup.
* Headings (`1.2 Scope`, `Article 5. Penalties`, ALL CAPS lines) start a new chunk, without overlap across headings.
* Tables stay in one chunk and are split only between rows; rows are stored as `a | b | c`. Cells are found from the gaps between words in the PDF (a gap wider than one font size starts a new cell).
* Multi-column pages are read column by column (content-stream order), so lines of neighbouring columns are never interleaved.
* Paragraphs are split on sentence boundaries, and the overlap starts on a sentence when possible. Chunks never cross a page, so `page` is exact; the one exception is a sentence that runs over a page break, which is completed on the page where it starts. A heading at the bottom of a page stays with its text on the next page.
* Garbled pages (over 30% unreadable characters) are skipped and logged. Ligatures, soft hyphens, control characters, private-use glyphs and line-end hyphenation are cleaned.

## Configuration

| Property | Env var (`.env`) | Default | Meaning |
|---|---|---|---|
| `app.chunk.size` | `CHUNK_SIZE` | 800 | max chunk size, approx. tokens |
| `app.chunk.overlap` | `CHUNK_OVERLAP` | 100 | overlap between consecutive chunks |
| `spring.ai.ollama.embedding.options.model` | `EMBEDDING_MODEL` | nomic-embed-text | embedding model, stored in metadata |
| `spring.ai.vectorstore.pgvector.dimensions` | `EMBEDDING_DIMENSIONS` | 768 | must match the model (nomic-embed-text 768, all-minilm 384, mxbai-embed-large 1024) |
| `spring.ai.ollama.base-url` | `OLLAMA_BASE_URL` | `http://host.docker.internal:11434` (Compose) / `http://localhost:11434` (IntelliJ) | where Ollama runs |
| `app.resources.path` | `APP_RESOURCES_PATH` | `/data/resources` (Compose) / `./resources` | folder with PDFs (mounted read-only) |
| `app.ingest.on-startup` | `APP_INGEST_ON_STARTUP` | true | scan the folder when the service is ready |
| `app.ingest.reindex-on-model-change` | `APP_REINDEX_ON_MODEL_CHANGE` | true | before that scan, run a full re-index if the stored vectors were made with another model or size (Task 4) |

No real secrets are committed. `.env.example` contains local-only placeholders for Compose's required variables; change them for non-local deployments. Keep `.env` local (it is git-ignored). Ollama runs on the host and needs no API key.

## Run

In PowerShell, from the repository root:

```powershell
if (!(Test-Path .env)) { Copy-Item .env.example .env }
notepad .env
ollama pull nomic-embed-text
docker compose up --build -d
docker compose ps
```
The `if` guard keeps an existing `.env` from being overwritten. Ollama must be running on the host before startup ingestion begins. Only the gateway (8080) is public; Eureka (8761) and Postgres (5432) listen on localhost only.

## REST API (through the gateway, port 8080)

| Method and path | Purpose |
|---|---|
| `POST /ingest-static/ingest/scan` | ingest every PDF in the resources folder |
| `POST /ingest-static/ingest/file?name=<file.pdf>` | ingest one PDF |
| `GET  /ingest-static/ingest/sample?count=20` | random stored chunks for the manual quality check (max 100) |
| `GET  /ingest-static/ingest/documents` | stored documents: `docId`, source, version, checksum, chunk count |
| `DELETE /ingest-static/ingest/documents/{docId}` | delete all chunks of a document (Task 3) |
| `DELETE /ingest-static/ingest/documents?name=<file.pdf>` | same, by file name |
| `GET  /ingest-static/ingest/orphans` | orphan check over the whole table |
| `GET  /ingest-static/ingest/search?q=<text>&k=5` | similarity search, to confirm deleted content is no longer returned |
| `GET  /ingest-static/ingest/manifest` | the manifest (Task 4) |
| `GET  /ingest-static/ingest/manifest/reconcile` | drift between the manifest and the vector store |
| `GET  /ingest-static/ingest/reindex` | configured model, stored vector size, whether a re-index is needed |
| `POST /ingest-static/ingest/reindex` | full re-index with the configured embedding model |

Status values: `INGESTED`, `SKIPPED_UNCHANGED`, `UPDATED`, `FAILED`. An unchanged checksum skips extraction and storage; an update increments the stored document version. Errors for a single file return HTTP 400 with `{"error": "..."}`. A batch scan logs and reports a failed file while continuing with the remaining PDFs.

## Task 2: Update process

1. `doc_id` is stable for the path while SHA-256 `checksum` identifies the bytes, so each scan can distinguish unchanged and changed PDFs. An unchanged file is skipped before it is even parsed.
2. The update extracts and chunks the changed PDF using `max(stored version) + 1`; the prior chunks remain in place while the replacement chunks are prepared.
3. `PgVectorChunkRepository.replaceDocument` takes a per-document advisory lock, adds the replacement chunks (embedding included) and deletes chunks with any other checksum, all inside one Spring-managed PostgreSQL transaction. Other connections keep seeing the old version until the commit, then only the new one. If embedding, insertion, or deletion fails, PostgreSQL rolls back both operations.
4. After a successful commit, the result reports `UPDATED` and the replacement chunk count. A subsequent scan with the same bytes reports `SKIPPED_UNCHANGED`.

Demo: `docs/task2-demo/sample-tables-v2.pdf` is a changed version of `resources/sample-tables.pdf` (higher fees, two more categories, one more region, a new section). Copy it over `resources/sample-tables.pdf` and call `POST /ingest-static/ingest/file?name=sample-tables.pdf`: the result is `UPDATED`, version 2, 5 chunks (was 4). It is kept outside `resources/` on purpose: a copy inside would be ingested as a second document.

## Task 3: Delete process

1. `DELETE /ingest/documents/{docId}` (or `?name=file.pdf`, which computes the same `doc_id`) looks the document up. If no chunk has that `doc_id`, nothing changes and the answer is HTTP 404 with `"status": "NOT_FOUND"` and `"message": "No document with doc_id ... exists; nothing was deleted"`. Deleting twice is therefore safe.
2. `PgVectorChunkRepository.deleteDocument` removes every chunk with that `doc_id` (all versions) in one transaction, under the same per-document advisory lock as ingestion, so a delete never interleaves with an update of the same document.
3. Afterwards the service counts the rows still carrying the `doc_id` (must be 0) and runs the **orphan check** over the whole table. An orphaned vector is a row no document owns any more: a row missing one of the six metadata keys, a row without an embedding, or a row of an older version of a document that has a newer one (left by an interrupted, non-atomic update; the old code could leave these). The result reports each count and `orphanVectors`; the same check is available at `GET /ingest/orphans`.
4. The answer is HTTP 200 with `"status": "DELETED"`, `deletedChunks`, `remainingChunks: 0` and the orphan report. If the PDF is still in the resources folder, the message says so: the next scan would ingest it again, so remove the file to delete the document for good. The delete never touches the file itself (the folder is mounted read-only).

Example (PowerShell):

```powershell
Invoke-RestMethod http://localhost:8080/ingest-static/ingest/documents
Invoke-RestMethod -Method Delete http://localhost:8080/ingest-static/ingest/documents/doc-dc2087d85183ba30
Invoke-RestMethod http://localhost:8080/ingest-static/ingest/orphans
Invoke-RestMethod "http://localhost:8080/ingest-static/ingest/search?q=Category 1 Team A cost per GB&k=5"
```

## Task 4: Manifest and re-index

**Manifest.** Table `ingest_manifest`, one row per document: `doc_id`, `source`, `checksum`, `version`, `embedding_model`, `embedding_dimensions`, `chunk_count`, `ingested_at` (when this version of the content was stored) and `indexed_at` (when its vectors were last computed). It is written in the **same transaction** as the chunks: on ingest and update (`replaceDocument`), on delete (`deleteDocument`, removes the row) and on re-index. So a failed update or delete leaves both unchanged, and the manifest can never describe chunks that are not there. A document stored before the manifest existed gets its row on the next scan (`SKIPPED_UNCHANGED` path).

**Reconciliation.** Compares the manifest with what `vector_store` really holds, per document: present on both sides, chunk count, checksum, version, embedding model, vector size, and chunks without `doc_id`. Three ways to run it:

* `.\scripts\reconcile.ps1`: calls the service, prints the manifest and the drift, exit code 0 = zero drift, 1 = drift.
* `Get-Content scripts\reconcile.sql | docker compose exec -T pgvector psql -U rag -d ragdb`: the same check in plain SQL, straight on the database (read-only).
* `GET /ingest/manifest/reconcile`: `{"drift":[],"driftCount":0,"ok":true,...}`.

**Full re-index with another embedding model.** Set `EMBEDDING_MODEL` and `EMBEDDING_DIMENSIONS` in `.env` (for example `all-minilm` / `384`), pull the model (`ollama pull all-minilm`) and restart (`docker compose up -d`). At startup `ingest-static` sees that the stored vectors were made with another model or size and re-indexes everything before its scan; `POST /ingest/reindex` does the same on demand. `ReindexService`:

1. takes the index lock exclusively (ingests and deletes wait),
2. creates `vector_store_reindex` with a `vector(N)` column for the new size, and embeds every stored chunk again with the new model (same id, text and metadata, `embedding_model` updated),
3. drops `vector_store`, renames the new table to `vector_store`, recreates the HNSW cosine index `spring_ai_vector_index`,
4. updates the manifest (`embedding_model`, `embedding_dimensions`, `indexed_at`),

all in **one PostgreSQL transaction** (DDL included). Until the commit, queries use the old index; if Ollama fails halfway, nothing changes. The result includes a reconciliation, which must show zero drift. Switching back (`nomic-embed-text` / `768`) works the same way. Note that all services read the same `EMBEDDING_MODEL`, so queries are embedded with the new model too.

## Tests

```powershell
mvn -pl ingest-static -am test
```

* **Unit tests** (50): chunking, cleaning, PDF extraction, the ingestion service with an in-memory store.
* **Integration tests** (17, `PgVectorIngestionIntegrationTest`): the real Spring context, `PgVectorStore` and transactions on a real PostgreSQL + pgvector database; only the embedding model is replaced by a deterministic fake, so Ollama is not needed. They start a `pgvector/pgvector:pg16` container when Docker is running, or use an existing database when `IT_DB_URL`, `IT_DB_USER` and `IT_DB_PASSWORD` are set (it needs the `vector`, `hstore` and `uuid-ossp` extensions, as in `init-db/`). Without either they are reported as skipped.

| Integration test | Proves |
|---|---|
| `sampleSetIsIngestedEndToEndWithFullMetadataOnEveryChunk` | the three sample PDFs end to end; every row has all six metadata keys and an embedding; table rows keep their columns |
| `reRunningTheSameFilesCreatesNoDuplicates` | second scan is `SKIPPED_UNCHANGED`, row count unchanged, no duplicate `(doc_id, chunk_index)` |
| `changedFileIsDetectedAndChunkCountAfterUpdateMatchesExpected` | changed checksum is detected; **after the update the stored chunk count equals the expected count**; only the new checksum and version 2 remain |
| `readersNeverSeeAMixOrAnEmptyResultDuringAnUpdate` | while the update has already inserted new rows, another connection still sees exactly the old version (never a mix, never empty) |
| `failureMidUpdateLeavesThePreviousVersionIntact` | embedding fails after part of the new version was inserted: the table is byte-for-byte the same as before; a retry then succeeds |
| `failureDuringFirstIngestStoresNothingAndCanBeRetried` | a failed first ingest leaves no partial document |
| `deletingByDocIdRemovesAllItsChunksAndTheOrphanCheckReportsZero` | delete removes every chunk of the document and nothing else; orphan check reports 0 |
| `aQueryAboutDeletedContentNoLongerReturnsIt` | a similarity search that returned the chunk as top hit no longer returns anything from the deleted document |
| `deletingANonExistentDocumentIsSafeAndReturnsAClearMessage` | unknown `doc_id`: `NOT_FOUND`, clear message, table unchanged row for row |
| `deletingAnUpdatedDocumentRemovesEveryVersion` | delete by file name after an update leaves 0 rows |
| `orphanCheckFindsLeftoverVectors` | the check is not trivially zero: it finds a stale-version row and a row without `doc_id` |
| `manifestRecordsEveryFieldForEachDocument` | after ingesting the sample set, each manifest row has the file's checksum, version 1, both timestamps, the model, 768 and the real chunk count |
| `manifestFollowsUpdatesFailuresAndDeletes` | update: new version, checksum, chunk count; failed update: manifest unchanged; delete: row gone; zero drift after each step |
| `reconciliationShowsZeroDriftAndCatchesRealDrift` | zero drift on a clean store; a removed chunk, a missing manifest row and a manifest-only row are each reported |
| `anUnchangedDocumentWithoutManifestEntryGetsOneOnTheNextScan` | data from before the manifest is backfilled by the next scan |
| `fullReindexWithADifferentEmbeddingModelWorksOnTheSampleSet` | sample set re-indexed from model A (768) to model B (384): same ids, texts and metadata, column is `vector(384)`, HNSW index rebuilt, manifest updated, zero drift, search and new ingests work |
| `failedReindexLeavesTheOldIndexIntact` | Ollama fails halfway through the re-index: table, vectors, size and manifest unchanged, no staging table left |

## Test results

Environment: Linux, Java 21, Maven 3.9, PostgreSQL 16 + pgvector 0.6, 2026-12-06.

| Check | Result |
|---|---|
| `mvn -pl ingest-static -am test`: 67 tests (50 unit + 17 integration on real pgvector) | OK, 0 failures |
| Integration tests fail when `@Transactional` is removed from `replaceDocument` (3 of 6 fail), so they really test atomicity | OK |
| Service jar started against PostgreSQL: startup scan ingests 3 PDFs (8 / 4 / 8 chunks) | OK |
| Every stored row has `doc_id`, `version`, `source`, `page`, `chunk_index`, `checksum` (SQL check: 0 rows missing a key) | OK |
| Re-run: all `SKIPPED_UNCHANGED`, count stays 20 | OK |
| Update `sample-tables.pdf` to v2: `UPDATED`, version 2, 5 chunks; re-run skips it | OK |
| Update while the embedding service is down: HTTP 400 "previous chunks were retained", old 4 chunks still there; retry succeeds | OK |
| Broken file in the folder: reported `FAILED`, the other files continue | OK |
| Missing file: HTTP 400 `{"error":"File not found: nope.pdf"}` | OK |
| Task 3 via REST: `DELETE /ingest/documents/{docId}` removes 4 of 4 chunks, `remainingChunks` 0, orphan check 0; the search that returned the deleted chunk (score 1.0) no longer returns it; deleting again gives HTTP 404 `NOT_FOUND` "nothing was deleted"; delete by name works | OK |
| Task 4 via REST: manifest shows 3 documents (doc_id, checksum, version 1, nomic-embed-text, 768, 8 / 4 / 8 chunks, timestamps); reconcile `driftCount: 0`; `reconcile.sql` prints "OK: zero drift" and reports a deliberately removed chunk and a changed model as drift | OK |
| Task 4 re-index: restart with `all-minilm` / 384: log "Embedding model changed ... Running a full re-index", "Full re-index done: 3 documents, 20 chunks, [nomic-embed-text] (768 dims) -> all-minilm (384 dims) ... drift: 0"; column is `vector(384)`; the search still finds the right chunk; restart with `nomic-embed-text` / 768 re-indexes back, again with zero drift | OK |
| Manual check of 20 random chunks (`GET /ingest/sample?count=20`): no broken or garbled text, tables keep columns, columns not interleaved | OK, see [docs/manual-check-20-chunks.md](docs/manual-check-20-chunks.md) |

Embeddings in this run came from a local stand-in for Ollama, because Ollama could not be installed in the test environment. The stored text does not depend on the embedding model, but run the stack once with real Ollama (`docker compose up`) before the demo.

## Acceptance criteria

| Criterion | Where |
|---|---|
| **Task 1** | |
| Sample PDFs incl. tables and multiple columns ingested end to end | `resources/` (`sample-tables.pdf`, `sample-two-columns.pdf`, `sample-policy.pdf`), startup scan; `sampleSetIsIngestedEndToEndWithFullMetadataOnEveryChunk` |
| Full metadata schema on every chunk | `Chunk.metadata()`; `ingestsAPdfWithFullMetadataOnEveryChunk`, `sampleSetIsIngestedEndToEndWithFullMetadataOnEveryChunk` |
| Chunk size, overlap, embedding model configurable and documented | Configuration table above |
| Re-running the same file creates no duplicates | `reRunningTheSameFileCreatesNoDuplicates`, `reRunningTheSameFilesCreatesNoDuplicates` (real DB) |
| Task 3 via REST: `DELETE /ingest/documents/{docId}` removes 4 of 4 chunks, `remainingChunks` 0, orphan check 0; the search that returned the deleted chunk (score 1.0) no longer returns it; deleting again gives HTTP 404 `NOT_FOUND` "nothing was deleted"; delete by name works | OK |
| Manual check of 20 random chunks shows no broken or garbled text | `GET /ingest/sample?count=20`; result in `docs/manual-check-20-chunks.md` |
| **Task 2** | |
| Changed file detected by checksum, unchanged file skipped | `changedFileIsDetectedAndChunkCountAfterUpdateMatchesExpected`, `reRunningTheSameFilesCreatesNoDuplicates` |
| Old chunks replaced atomically: never a mix, never empty | `replaceDocument` (one transaction + advisory lock); `readersNeverSeeAMixOrAnEmptyResultDuringAnUpdate` |
| Failure mid-update leaves the previous version intact | `failureMidUpdateLeavesThePreviousVersionIntact`, `failedUpdateRetainsPreviousChunksAndCanBeRetried` |
| Test confirms chunk count after the update matches the expected count | `changedFileIsDetectedAndChunkCountAfterUpdateMatchesExpected` (expected count computed independently from the new file) |
| **Task 3** | |
| Deleting by doc_id removes all of its chunks | `DeletionService`, `deleteDocument`; `deletingByDocIdRemovesAllItsChunksAndTheOrphanCheckReportsZero`, `deletingAnUpdatedDocumentRemovesEveryVersion` |
| A query about the deleted content no longer returns it | `aQueryAboutDeletedContentNoLongerReturnsIt`; `GET /ingest/search` |
| An orphan check reports zero leftover vectors | `orphanCheck` (in every delete result and `GET /ingest/orphans`); `orphanCheckFindsLeftoverVectors` proves it detects leftovers |
| Deleting a non-existent document is safe and returns a clear message | `deletingANonExistentDocumentIsSafeAndReturnsAClearMessage`, `deletingANonExistentDocumentIsSafeAndSaysSo`, `deletingTwiceIsSafe` |
| **Task 4** | |
| The manifest records doc_id, checksum, version, timestamp, embedding model and chunk count | table `ingest_manifest`, `GET /ingest/manifest`; `manifestRecordsEveryFieldForEachDocument`, `manifestFollowsUpdatesFailuresAndDeletes` |
| A reconciliation script shows zero drift between manifest and vector database | `scripts/reconcile.ps1`, `scripts/reconcile.sql`, `GET /ingest/manifest/reconcile`; `reconciliationShowsZeroDriftAndCatchesRealDrift` |
| A full re-index with a different embedding model works on the sample set | `ReindexService`, `POST /ingest/reindex`, automatic at startup; `fullReindexWithADifferentEmbeddingModelWorksOnTheSampleSet`, `failedReindexLeavesTheOldIndexIntact` |

## Epic 2: MCP, Story 1, Task 1: the `search_knowledge` tool

`mcp-kb-server` is an MCP server (Spring AI 2.0.0, Streamable HTTP). Any MCP client can connect to it, discover the tool `search_knowledge`, and search the ingested PDFs.

```
MCP client  ->  api-gateway :8080  ->  mcp-kb-server /mcp  ->  retrieval-post /retrieval/search  ->  Ollama (query embedding) + pgvector
                                       validates, formats      vector search, filter, citations
```

Endpoint: `http://localhost:8080/mcp-kb-server/mcp`

### Input

| Argument | Type | Rules |
|---|---|---|
| `query` | string, required | 1 to 1000 characters, not blank |
| `filter` | object, optional | any of `doc_id` (`doc-` + 16 hex), `source` (file name), `version`, `page`; exact match, combined with AND; other fields are refused |
| `top_k` | integer, optional | 1 to 20, default 5 |

The schemas are plain files: `mcp-kb-server/src/main/resources/mcp/search_knowledge.input.schema.json` and `...output.schema.json`. The input file is both published to clients and used to validate calls, so they cannot differ.

### Output

`count` and `results`, best match first. Each result has `rank`, `score` (cosine similarity), `text`, and a `citation`: `label` (`sample-policy.pdf, p. 2`), `doc_id`, `source`, `version`, `page`, `section`, `chunk_index`, `chunk_id`, `checksum`. No match is `count: 0`, not an error.

### Errors

A failed call has `isError: true` and always the same shape, as structured content and as JSON text:

```json
{"error": {"code": "INVALID_ARGUMENT", "message": "Invalid arguments for search_knowledge. ...", "retryable": false,
           "details": [{"field": "top_k", "rule": "maximum", "message": "must have a maximum value of 20"}]}}
```

| Code | When | `retryable` |
|---|---|---|
| `INVALID_ARGUMENT` | the arguments break the schema; `details` lists every bad field | false |
| `KNOWLEDGE_BASE_UNAVAILABLE` | retrieval-post, the database or Ollama is down | true |
| `KNOWLEDGE_BASE_TIMEOUT` | no answer within `APP_RETRIEVAL_READ_TIMEOUT` (25s) | true |
| `INTERNAL_ERROR` | anything unexpected; details are in the server log only | false |

### Design notes

* **`retrieval-post` got its first endpoint**, `POST /retrieval/search`, because the tool must wrap the RAG pipeline and the retrieval modules were empty. It does vector search, metadata filter and citations. Query expansion (Epic 1, Story 3) and reranking (Story 4) are not built yet; they can be added behind the same endpoint without changing the tool.
* The SDK's own argument check answers with plain text, so it is switched off and the tool validates with the same schema itself (`McpToolsConfiguration`, `ToolSchema`).
* The output schema also describes the error shape, because the official TypeScript SDK (and so MCP Inspector) validates error answers against it.
* With a filter, HNSW can return fewer than `top_k` rows. `hnsw.iterative_scan` (pgvector 0.8+) makes it keep looking.
* Only HTTP for now. stdio, resources and CI belong to Tasks 2 to 4; authentication to Story 4.

### Checks

```powershell
mvn -pl retrieval-post,mcp-kb-server -am test     # 37 tests; Docker must be running, or 4 are skipped
cd scripts/mcp-inspector
npm install
npm run check                                     # official MCP Inspector against the running stack, 8 checks
npm run ui -- --server-url http://localhost:8080/mcp-kb-server/mcp --transport http
```

| Definition of done | Proof |
|---|---|
| JSON schema (query, filter, top_k) with clear descriptions and input validation | schema files; `theToolIsListedWithADescribedSchema`, `invalidInputReturnsAStructuredError` (13 cases) |
| Returns chunks with citation metadata | `aValidCallReturnsChunksWithCitations`; on real pgvector: `theClosestChunkComesFirstWithItsFullCitation`, `everyFilterFieldRestrictsTheResults` |
| Invalid input returns a structured error | `invalidInputReturnsAStructuredError`, `everyProblemIsReportedAtOnce` |
| Passes MCP Inspector checks | `scripts/mcp-inspector/check.mjs`, Inspector 2.21.0, including `tools/list --strict` |

Checked on 2026-12-29 with all services running and real PostgreSQL + pgvector 0.8.7, through the gateway. Embeddings came from a local stand-in for Ollama, and the Docker images were not built there, so run the stack once with Docker and real Ollama before the demo.

## Known limits

* Table and column detection are heuristics. Tables whose cells PDFBox returns on separate lines, or whose columns are closer than one font size, are stored as running text (no data lost).
* Scanned PDFs (images only) are rejected with a clear message; there is no OCR.
* The PDFBox warning `Using fallback font LiberationSans` is harmless: the container lacks the PDF's standard font and uses a substitute; text extraction is not affected.
* A re-index re-embeds the stored chunks; it does not re-parse the PDFs. To re-chunk with new chunk settings, delete the documents and scan again.
* The re-index runs in one transaction; for very large libraries it holds the index lock for the whole run (fine for the sample set, plan a window for big ones).
* Small models have short inputs (all-minilm about 256 tokens, mxbai-embed-large 512); Ollama truncates longer chunks, so their vectors cover the start of each chunk only.

## Definition of done (baseline), for the team
- [ ] Code reviewed and merged to main
- [x] Tests pass (67/67, see Test results)
- [x] No secrets in the repository (only local placeholders in `.env.example`)
- [x] README updated
- [ ] Demo to the product owner

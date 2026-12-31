# Telangana civil writ preparation lab

[Source, paths and statement notes](Day-3-source.md) · [Run the base system](../README.md) · [Requirements](trace.csv)

## What this exercise demonstrates

A law firm can keep immutable source versions, assemble one indexed preparation copy, have a separately authorised advocate approve that exact revision, then rehearse receipt, scrutiny, a linked correction and simulated registration. The app has no court integration. A simulated receipt is neither proof of filing nor service. A role in a local test realm does not verify professional enrolment. No deadlines or fees are inferred.

### Source register and decisions

* [Telangana e-filing rules, Gazette, 29 October 2020](https://tg.tshc.gov.in/documents/2024_08_04T09_37_29_praveenkumar.pdf), especially 3.4, 6–8. The exercise holds an output above 20,000,000 bytes for manual split review. The rules describe sequential parts or a designated centre. Confirm portal units before use. Searchability, master-index navigation and source authentication are separate checks.
* [Telangana Gazette amendments, 22 June 2026](https://tg.tshc.gov.in/documents/2026_07_22T13_44_05_efiling_rules.pdf), amendments to Rules 6 and 8. Review typography, accessible text and structure, alternative descriptions, transcripts, hyperlinks and handwritten material with the current applicable rules. The demo does not certify tagged PDF, OCR accuracy, scan resolution, legal sufficiency or signature validity. Check later notices and the relevant bench with a practitioner.
* [eFiling 3.0 user manual](https://services.tshc.gov.in/documents/admin_27_2021_07_03_12_08_25.pdf). Index page ranges inform the UI. This application does not reproduce the official portal or submit to it.

The profile TG-HC-WRIT-DEMO-2026-06-v1 recognises only the telangana-writ-demo profile and NEW intake. Requiring a petition, affidavit and annexure is an exercise fixture. Vakalatnama is selectable. A 25 MB per-file cap, 100 MB selected input limit, one index page, 30 items, ASCII filename convention, 500 source pages per file and text extraction limit are product decisions. A page containing even one extractable character can satisfy the text heuristic. PDFBox does not perform OCR here. The conservative gate also holds encrypted or structurally unsuitable PDFs, including active forms, signatures, annotations and name dictionaries. Preserve and examine originals. Never assume a merged derivative still authenticates a signature.

## Local setup and demonstration

1. Follow the repository README for PostgreSQL, the Keycloak realm and the web client. Flyway adds V3 on start. Back up data before migrations. Use an isolated local environment and synthetic text PDFs.
2. Install ClamAV, refresh its databases and run clamscan on a harmless local test file. In the Spring terminal set the absolute scanner path, for example in PowerShell `$env:DOCKET_SCANNER = "C:\\Program Files\\ClamAV\\clamscan.exe"`. Ensure the runtime can read definitions and write a private temporary directory. A missing binary, scanner error or timeout keeps bytes quarantined. Correct the scanner and reselect the same file in the same session. Verify database freshness and coverage separately.
3. PostgreSQL is sufficient for local bytes. To use the MinIO SDK, precreate a private bucket. Set DOCKET_S3 to the trusted endpoint, DOCKET_BUCKET to its name and DOCKET_ACCESS and DOCKET_SECRET to restricted keys outside Git. Use TLS outside a disposable loopback lab. Retain the same bucket for objects already stored. The database still holds staging bytes, extracted text, manifest and assembled output. Never publish the bucket.
4. Create three isolated browser profiles. Register an owner, an advocate and an unrelated reviewer. Copy the reviewer subject under Account. Leave this account outside the firm, even as an invitee. Default rehearsal is disabled. To enable only the local zero-fee scenario set `$env:DOCKET_REVIEWER = "replace-with-reviewer-subject"` and `$env:DOCKET_ZEROFEEREHEARSAL = "true"` in the API terminal. Restart Spring and sign in again. This models a zero-due test path only. It cannot settle or waive a fee.
5. Create a firm, invite the advocate with ADVOCATE and accept. Create a client and case, then assign the advocate by ID. Enter the firm code and load cases in the advocate profile. Expand Documents and filing.
6. Upload fictional petition.pdf, affidavit.pdf and exhibit.pdf with their corresponding classes. A repeated filename creates a higher revision. A failed transfer can be continued by reselecting identical bytes, class and filename in the same tab. An incomplete upload cannot be read. Search by filename or extracted words. Clear the query to see all states.
7. Add one revision per filename to the index. Reorder with Move up. Assemble, inspect the downloaded copy and compare the manifest ranges and bookmarks. Record specific review evidence before approval. The server accepts a nonempty note, so it cannot establish review quality. Assembly and export issue no receipt.
8. If enabled, queue the approved rehearsal from the approving account. Pass only the workspace code, matter UUID and packet UUID to the reviewer. In Registry simulator receive the attempt, inspect the PDF and either register or record a defect page and reason. The reviewer consumes a pending database outbox entry manually. No background worker or network transmission runs.
9. Reload documents in the firm. On return, select a revised document or change order, describe the resolution and assemble again. The new packet links to its returned predecessor. Compare the manifests and repeat review and queueing. All receipt and registration references start with SIM-. Never enter these in court systems.

## API contract for this slice

Use the existing session, X-Firm header and X-CSRF-TOKEN for writes. Routes are relative to /v1/matters/{matter}/filing. This scoped contract is an extension. It does not yet implement every path or error envelope of the original OpenAPI proposal.

|Method and path|Input and expected result|
|---|---|
|GET base|Optional q up to 100 characters. Lists document metadata, packet history, role, release and rehearsal flag|
|POST /uploads|JSON id (client UUID), name, kind, size in bytes and digest (lowercase SHA-256). Returns received offset. Reuse the same tuple on reconnect|
|PUT /uploads/{id}?offset=0|Octet stream up to 1 MiB, exact current offset. 409 on stale or oversized append relative to reserved length|
|POST /uploads/{id}/finish|Hash, scan and inspect complete bytes. Check state even after HTTP 200. REJECTED needs a new ID, QUARANTINED supports retry|
|GET /documents/{id}|Attachment for assigned actors only, READY required|
|POST /packets|JSON order (array of revision UUIDs), plus resolution after return. Returns 201, digest, ETag and manifest|
|GET /packets/{id}|Assigned advocate downloads the labelled PDF|
|POST /packets/{id}/approve|Quoted digest as If-Match and JSON note. 412 if stale, 403 without advocate role|
|POST /packets/{id}/rehearse|Same If-Match. Opt-in local queue. The approved packet UUID identifies the attempt|
|POST /packets/{id}/registry|Independent subject sends action RECEIVE, RETURN with note and page, or REGISTER|
|GET /packets/{id}/registry|Independent reviewer can download only while RECEIVED|

## Architecture and failure reasoning

The database lock from Day 2 serialises operations inside one firm. Content hashes check byte equality, not malware or authorship. Offsets prevent duplicate appends. Separate per-version UUIDs protect original references. A committed S3 write may become orphaned on database rollback. The deterministic key makes retried storage converge, but an orphan collector, immutable bucket policy, backup and purge procedures still need implementation. PostgreSQL enforces tenant policies on all three new tables. Assignment is checked separately on every firm-side call. The independent reviewer is a special simulator capability bound to a configured subject.

The manifest binds release, matter, version, file class, filename, revision, inclusive range, source UUID and source digest in order. The approval digest includes the actual PDF hash. One fixed index page gives a single pass. If inputs have 9, 1 and 1 pages, the last starts at 12. Replacing 9 with 10 moves it to 13. A finished upload supersedes unsent reviews conservatively. Previously queued attempts keep their frozen bytes. State and the outbox row commit together. Repeated receipt and registration calls read the same references. Only one defect is recorded per return. There is no separate defect owner, automatic new draft, polling relay, independent simulator database or unknown-outcome reconciliation.

For B bytes and k chunks, the digest is O(B). Rewriting growing bytea values can copy O(kB) bytes. Moving upload parts to external multipart storage would reduce write amplification. PDF merging needs memory proportional to selected bytes plus decoded PDF resources. The size caps do not bound decompressed complexity. Current page checks may revisit pages. Synchronous scanning and assembly hold a firm lock. Production requires isolated bounded workers, timeout and resource controls, reliable definition updates, a cleanup policy for abandoned uploads, a reviewed profile publisher and a real legal review gate. Filename substring search can scan the directory. PostgreSQL text search uses a GIN expression index. No benchmark is claimed.

## Checks and learning exercises

Run ./mvnw test in services/filing-core with the Day 2 test database settings. The default FilingTest fixture substitutes a clean result only inside test code. Set TEST_SCANNER to a real scanner executable to use it. Optionally set TEST_S3 to a disposable endpoint with a precreated docket-private bucket and DOCKET_ACCESS and DOCKET_SECRET. For browser tests, install Python Playwright and reportlab, install Chromium, run all three services and set TEST_FILING=1 before python tests/membership.py. The checked-in browser test covers upload through approval and offboarding. Use the manual three-profile instructions above for independent scrutiny.

* Local JUnit Console with Java 21, PostgreSQL 16.4, PDFBox 3.0.7, MinIO SDK 8.5.17 and the Day 2 compiler process passed 14 tests. The integration run used a Moto S3 test double, not a real MinIO deployment. S3 PUT and GET and original byte equality were exercised. The local scanner was ClamAV 1.4.6 with one custom benign exercise signature. The official daily database download returned HTTP 403. The scanner detected the exercise marker and processed generated PDFs. This proves neither production malware detection nor database currency.
* Fault checks included duplicate chunk, incomplete finish, invalid digest, missing scanner, name and size boundaries, missing annexure, cross-scope denial, invalid approval, supersession, old revision token, repeated receipt, empty return, unchanged correction and repeat registration. PDFBox reopened the 12-page result and followed the last bookmark. The replacement manifest moved the exhibit to page 13.
* React and TypeScript built. A two-account 390 px Chromium journey used real local Keycloak, PostgreSQL storage and the exercise scanner. A separate temporary three-account run restarted Spring with the independent reviewer and exercised queue, receive, PDF download, registration and refresh. The return and replacement path was exercised by Java tests. No real court, payment provider or production scanner service was contacted.

Interview prompts and practical drills

1. Why can a hash match while the file is unsafe? The uploader also chooses the digest. Compare byte identity, authenticated authority and scanner outcome independently.
2. Why do we need a separate If-Match when a firm lock exists? A lock protects one transaction. A digest connects a later browser action to the exact reviewed content. Try assembling again from a second tab.
3. Why keep returned packets? Historical bytes and ranges explain a defect. Demonstrate moving an exhibit one page while preserving its original UUID.
4. How would you harden the simulator? Separate the receipt consumer, persist inbox deduplication, restrict read grants and reconcile uncertain outcomes before retries. Trace duplicates with metadata, never document bodies.

Engineering comparisons from Session 3 apply here. FilingTest.fullJourney exercises repeatable handoffs and object-level checks relevant to AWS reliability and Salesforce access-control study. V3 constraints and rollback semantics support database engineering practice. No affiliation or endorsement is implied.

[Implementation CI 53010203163](https://github.com/Pranet20/DocketTrail/actions/runs/53010203163) passed on b86be38. The workflow runs Maven against PostgreSQL and builds the frontend. Browser, ClamAV and S3-emulator exercises are separate local checks.

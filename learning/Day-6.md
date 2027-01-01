# Day 6 • local document intelligence

[Source listings and statement guide](Day-6-source.md) · [Traceability](trace.csv) · [Previous finance exercise](Day-5.md)

This is a local, English, synthetic-data exercise. It changes no signed PDF. Only an assigned advocate can change a party name. Reading a suggestion never approves a packet, resolves a defect or makes an image-only document eligible for filing.

## Start on Windows

Use the repository README for Keycloak, PostgreSQL, Spring, Vite and a working scanner. Install Python 3.12 and Tesseract with English data. Check that tesseract is on PATH. From the repository root in PowerShell run the following commands.

~~~powershell
py -3.12 -m venv .venv
$env:DOCKET_PYTHON = (Resolve-Path .venv\Scripts\python.exe).Path
$env:DOCKET_WORKER = (Resolve-Path services\intelligence\worker.py).Path
& $env:DOCKET_PYTHON -m pip install -r services\intelligence\requirements.txt
tesseract --list-langs
& $env:DOCKET_PYTHON services\intelligence\evaluate.py
& $env:DOCKET_PYTHON services\intelligence\holdout.py
$env:TEST_AI = "1"
Set-Location services\filing-core
.\mvnw.cmd test
~~~

Use a dedicated test database for the test command. Restore the development connection settings before launching Spring from the same terminal. On Linux the defaults are python3 and ../intelligence/worker.py relative to the filing-core working directory. Launching a packaged JAR elsewhere requires the absolute worker path. Do not commit a virtual environment. The process receives only selected environment variables. It must find the Tesseract executable and its default language directory without application secrets.

## Try the workflow

1. Open a synthetic matter as an assigned advocate. Upload a text PDF with a heading such as Affidavit and a separate line reading Petitioner: Mira Sen. Try a second image-only copy. The existing scanner gate must pass.
2. In Documents and filing, load documents. Preview pages using Tab and Enter on the page controls. Compare originals and use Document intelligence → Analyze document. Read the predicted type, score, page, flags, extracted text and labelled fields.
3. Check each suggestion against the original. Select a party before applying a name. Reject records feedback without changing the name. For scans and visually flagged pages use Manual party review, enter the verified page and type the name yourself. Manual review works even when Python is unavailable. After a change, refresh other sessions before acting on their old version.
4. Search analyzed pages for claimant. The concept dictionary also retrieves petitioner and applicant. A source identifier combines the immutable document UUID with its one-based page. Compare hits with the original. The active search set contains the latest READY revision per filename for this matter and model. Historical revisions remain available as originals.
5. Select Search exercise instructions instead and ask waiver approval. Try appeal deadline for an unsupported topic. D3, D4 and D5 references identify the local exercise instructions below. They have no authority outside the application. Use the question as a retrieval aid only.
6. For correction practice the independent registry reviewer can supply a primary finding and up to 19 extra lines, each containing category, page and reason. For example, INDEX 1 Update numbering. The current lead becomes the default assignee. An assigned advocate may delegate unresolved findings to assigned staff. Enter one nonblank resolution line per finding in order. Compare changed manifest entries and ranges after rebuilding. This comparison does not perform a visual redline.
7. The owner may invite ACCOUNTANT and SUPPORT accounts. Neither may access matter documents. Accountants can review exercise transactions. Support sees fixed-category tickets and resolves them independently of the financial desk. After a settled refund, the advocate may request repayment of the exact deficit for BASE or PAGES. Confirm that operation through the existing manual finance report. Pending or uncertain refunds are ineligible. A top-up is a new cash posting and preserves all earlier entries.

## Design decisions

* Spring owns access checks, storage and edits. A short transaction checks the firm lock, current membership, assignment, matter status, document state and digest. Python receives bounded inputs on standard input. Spring releases the transaction before inference and rechecks authorization and source state before publishing. Never put text or PDF bytes in command arguments.
* Each application instance allows two concurrent processes. The 45-second limit, two-million-byte output bound, 12-page PDF cap, 8000-character page cap and 20-document search ceiling are exercise controls. A busy, missing or failed worker leaves manual review usable. No persistent background queue, automatic retries or separate OS sandbox is present. A deployment would need resource and network isolation and a review of native parsing dependencies.
* Native text takes precedence. Very short nonblank pages use Tesseract with English single-block recognition. NumPy flags nearly empty and low-contrast renderings. Equal grayscale dimensions and pixel hashes flag exact render duplicates. Visual similarities, handwriting, mixed scripts, rotated text and mixed scan/text pages require further validation.
* A small TF-IDF logistic regression model trains from 12 embedded synthetic phrases at process start. The four labels are petition, affidavit, annexure and vakalatnama. Below 0.55 the model requests review. Scores are uncalibrated. The classifier never changes the uploaded category. Labelled extraction covers petitioner, respondent, applicant, advocate, case number, hearing date and deponent. This is pattern extraction, with manual review for uncertain pages. Numeric probabilities for field correctness have not been validated.
* Search maps synonyms to concepts before building normalized sparse TF-IDF vectors. Their dot product is cosine similarity. This supports a limited vocabulary. There is no general-purpose neural embedding model, vector database, external LLM or remote document API. Retrieval-augmented generation is extractive. It builds a short answer around one quoted source. Only a fully covered multi-concept query with score at least 0.45 and separation at least 0.08 gets an answer. Otherwise inspect ranked hits. A quotation can still be irrelevant, incomplete or untrue. Document instructions are inert text.
* A change stores reviewer, old and new value, prior version, source, page, decision and model where applicable. The server derives accepted text from its stored evidence. It increments the matter version, supersedes unsent packets and refuses changes to queued, received or registered matters. A manual correction may require new approval and a new exercise invoice. Existing financial entries stay attached to their original packets. Any associated refund or waiver requires separate review.

## Evidence register

| Retrieval ID | Controlled source in this repository |
| --- | --- |
| D3-size, D3-scan | Filing.start and Filing.finish |
| D3-count, D3-approval | Filing.build and Filing.approve |
| D4-expiry, D4-inventory | V4 dispatch expiry and Dispatch.event |
| D5-proof | Dispatch.attach |
| D5-rate | V5 invoice total and Billing.issue |
| D5-refund, D5-waiver | Finance.request, Finance.manager and Finance.decide, including the V6 role extension |

## Measured synthetic results

[First run](../services/intelligence/baseline.json) · [Revised results](../services/intelligence/results.json) · [Separate frozen-model layout check](../services/intelligence/holdout.json)

| Check | Result | Interpretation |
| --- | --- | --- |
| 16 short phrases outside training | 14 correct, macro F1 0.929 over four named classes | Four examples per class. REVIEW counts against recall |
| Original four PDF layouts | 1/4 correct per text and scan slice in v1, 4/4 in v2 | Development set. Version two excludes party labels during classification |
| English raster pages in development set | 1 edit in 317 characters, 12/12 expected fields found | Synthetic clean input only |
| Separate layout after freezing v2 | 4/4 classes on native and 4/4 on raster | Very small, same synthetic domain |
| Separate layout OCR | 1 edit in 449 normalized characters, 7/8 expected fields found | Native text matched 8/8. Manual OCR review remains mandatory |
| Quality | Blank, exact duplicate and low-contrast examples flagged | One example per defect. No population-level estimate |
| Exercise answer gate | 36/40 supported queries returned expected source, 20/20 unsupported queries abstained | Gate met on curated short prompts. No court-law or unrestricted document QA accuracy claim |

The evaluation script checks exact phrase separation, edit distance, classification by label, flags, synonym retrieval and the rule-answer gate. The second layout uses a different font, field order, geometry and raster resolution. It was run after the model was frozen. All data were produced locally. These are development measurements and cannot establish production accuracy.

## HTTP and failure scenarios

All paths begin with /v1/matters/{matter}/intelligence. Supply the current X-Firm header and session CSRF token on POST.

| Operation | Purpose |
| --- | --- |
| POST /{id}/analyze | Inspect the current READY version or reuse the matching cached release |
| POST /search | Submit query and rules boolean. Ranking returns source, quote, coverage and score |
| GET /review | Advocate-only current version, parties and decision history |
| POST /{id}/review | Submit version, zero-based party and entity, one-based page and ACCEPT, REJECT or MANUAL. Manual requires value |

Use TEST_AI=1 in addition to TEST_FILING=1 and TEST_FINANCE=1 for the browser exercise in tests/membership.py. The existing guide documents the required demo rates. Local automated PDF tests use the isolated clean scanner fixture. Quarantine is separately exercised. No live malware scan or external transmission is claimed.

## Local verification

The final PostgreSQL 16.4 run started 29 JUnit tests with zero failed or skipped. TypeScript and Vite built. The 390 px Chromium journey with two Keycloak sessions exercised keyboard preview, analysis, party review, scoped synonym search, an exercise-rule citation, packet preparation, payment and lookup, evidence delivery, refund comparison, access changes and logout. JUnit Console was used locally because Maven could not directly resolve its parent through this environment. GitHub Actions uses Maven. The browser session loaded the existing test fixture for scanner results.

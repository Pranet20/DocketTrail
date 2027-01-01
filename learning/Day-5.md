# Day 4 follow-up and Day 5 • from approved packet to reconciled journal

[Complete source and line notes](Day-5-source.md) · [Setup](../README.md) · [Earlier dispatch exercise](Day-4.md) · [Traceability](trace.csv)

This local training system uses fictional accounts and explicit manual exercise reports. It has no payment gateway, bank verification or court tariff feed. It issues an internal invoice record. It does not issue tax invoices or certify legal payment, filing or service. Never enter real payment credentials or client data.

## Reproduce the paid exercise

Use the existing PostgreSQL, Keycloak, scanner and web setup. Apply V5 through Spring Boot Flyway with a migrator distinct from the runtime role. Before starting Spring in PowerShell, set the following session variables.

~~~powershell
$env:DOCKET_DEMO_BASE = "50000"
$env:DOCKET_DEMO_PAGE = "125"
~~~

These values are teaching inputs. Both default to zero. Changing them affects newly issued invoices only. Existing pre-V5 approvals receive an invoice on first invoice request or successful gated operation. The reviewer's optional registry rehearsal still uses the prior configuration switch. No switch bypasses the financial check on new assignments.

1. Sign in as owner and invite a second test account as advocate. Accept and assign it to a matter. Upload three single-page searchable documents and assemble them with the master index. The advocate approves the packet.
2. Expand Invoice and refunds and choose View invoice. The four-page exercise costs 50,000 + 4 × 125 = 50,500 paise, or ₹505.00. The last page of the approved index supplies the count. The browser never sets the tariff. A zero invoice needs no order.
3. Request payment as advocate. In the owner session open Finance and support desk and refresh. Enter reference TEST-PAY, amount 50499 and outcome SETTLED. The mismatch creates UNKNOWN. Try dispatch to observe the block. Refresh and record a lookup for the same reference with 50500 and SETTLED. This is an operator exercising a scenario. No external lookup occurs.
4. Assign a delivery before requesting a refund. A new assignment requires a clear balance. Existing assignments are not retroactively withdrawn by a refund. To demonstrate a waiver instead, use a new packet, request the waiver, and have the owner or admin decide it. Declining permits another request. Approval clears the quote without a cash posting.
5. Refresh the advocate's invoice and reserve 40000 against BASE. A second reservation of 40000 now exceeds the remaining 10000. The 500 paise page component is separate. The independent reviewer approves the refund and reports TEST-REFUND with 40000 and SETTLED. A failed or declined refund releases the reservation. An unknown result holds funds pending lookup.
6. Paste the full synthetic statement below into the finance desk. A payment is positive, a refund negative. The current comparator expects the whole firm ledger and at most 1000 input rows. Use a fresh firm for this two-line example.

~~~text
TEST-PAY INR 50500
TEST-REFUND INR -40000
~~~

Each reference should show MATCH. Change a value to see MISMATCH, omit a row for LEDGER_ONLY or add an unfamiliar reference for EXTERNAL_ONLY. Duplicates fail validation. Comparison records an audit action and never changes a balance.

## What the journal means

| Event | Debit | Credit | Amount |
| --- | --- | --- | ---: |
| Confirmed exercise payment | CASH | CLIENT_FUNDS | ₹505 |
| Confirmed exercise refund | CLIENT_FUNDS | CASH | ₹400 |
| Net cash in this exercise | | | ₹105 |

The posting model treats received funds as held on behalf of a client. There is no revenue recognition, actual disbursement, tax engine or financial statement preparation. One immutable posting contains both account names and a shared positive amount. This gives each posting equal debits and credits by construction. The invoice is a fee snapshot. Reservations, payment requests, waivers and unknown reports never create cash.

## Invariants and operational limits

* Spring enters a transaction around each handler. The existing firm lookup locks its row before authorization and tenant binding. All participants using this path serialize reservations per firm. This coarse lock limits throughput and needs measurement before changing to invoice-level locking.
* PostgreSQL enforces composite keys, a unique active payment or waiver, one final report per order, one final transaction reference per firm and one journal row per order. Exact order and report retries return the prior result. A new event ID is required for lookup. Changing the transaction reference on an unresolved order is forbidden. Mistyped references require manual investigation.
* The assigned advocate initiates. The owner or admin reviews. The same identity cannot approve or report its own request. A reviewer may both approve a refund and record its simulated outcome. Only a trusted authenticated manager can report. There is no signed provider webhook or autonomous settlement process.
* New dispatch and filing rehearsal check paid + waived − reserved − refunded = total. An invoice that has been partially refunded cannot accept a top-up in this version. Review before refunding a packet needed for future work. Replaying a prior successful request does not create another assignment.
* The UI retains retry IDs in memory. After a lost response, reload the invoice and inspect orders before submitting another refund. Sensitive operations still require server-side authorization. The owner/admin desk shows financial metadata, redacted tickets, journal totals and recent selected audit events. It omits PDF bytes and document text. Dedicated accountant and support-only roles remain future work.
* Open returns count unresolved predecessors. The median is measured from recorded return to the earliest linked, non-superseded correction. Unknown legacy timestamps do not contribute to the median. Cause categorisation is pending.
* Track split physical custody with PICKUP A,B, PARTIAL B, RETURN A and CLOSE A,B. Each event preserves its remaining inventory. Repeating B or closing too early fails. Include custodian and signed receipt reference in the evidence text. The system has no independent proof of physical possession.
* A worker may open one fixed-category ticket per current active revision. Managers resolve tickets from the desk. An optional static searchable PDF up to 1,000,000 bytes may accompany an action. The scanner and PDF checks must succeed or the transition rolls back. An assigned advocate can retrieve the verified bytes through tracking. Evidence stays in PostgreSQL. In-app notifications still require refresh. Real provider verification, external messaging and automatic courier updates remain open.

## HTTP reference

Use the authenticated session, X-Firm and the Spring CSRF token for mutations. Amounts use integer paise. Paths are relative to /v1/finance unless listed in full.

| Method and route | Input and purpose |
| --- | --- |
| POST /matter/{matter}/invoice/{packet} | Idempotently issue or retrieve the approved invoice and its orders |
| POST /matter/{matter}/orders/{invoice} | id UUID, kind PAY or WAIVER with TOTAL, or REFUND with BASE or PAGES, and amount |
| POST /orders/{id}/approve or /decline | Independent reviewer decision |
| POST /orders/{id}/report or /lookup | Event id UUID, reference, currency, amount and outcome SETTLED, FAILED or UNKNOWN |
| GET /desk | Manager-only invoice, order, event, journal, support and audit projections |
| POST /compare | JSON array containing reference, currency and signedPaise per entry |
| POST /tickets/{job}/open or /resolve | Revision and a category for opening |
| POST /v1/dispatch/{id}/evidence | Multipart JSON change and a PDF file |
| GET /v1/dispatch/{id}/evidence/{revision} | Assigned advocate attachment |

A bad amount or malformed input normally yields 400. Hidden records return 404. Conflicts such as stale revisions and insufficient balance return 409. A mismatched payment report yields a recorded UNKNOWN result, so callers must inspect state even on HTTP 200.

## Test evidence

Java 21, PostgreSQL 16.4 and JUnit Console ran 24 tests with no failures or skips. TypeScript and the Vite build passed. The Playwright script ran with 390 px Chromium and two local Keycloak accounts. A temporary test launcher loaded the existing test-only scanner fixture. The run verified PDF preparation, mismatched payment, corrected lookup, assignment, exact document and evidence downloads, acknowledgement, partial refund, reverse posting, both statement matches, vendor controls and prior membership operations. No live scanner, court or provider was tested.

For reproduction run the README backend and web tests. For a browser replay start a clean local exercise with the rates above, scanner configured and services running. Set TEST_FILING=1 and TEST_FINANCE=1 before running tests/membership.py with Playwright, Chromium and reportlab installed. Use a disposable test database and synthetic documents only.

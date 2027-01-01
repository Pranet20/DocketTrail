# Earlier work • Day 6 review

[Acceptance register](trace.csv) · [Exercise guide](Day-6.md)

This review distinguishes exercise coverage from business acceptance. The register still uses Partial when the complete acceptance criteria, operational integration or practitioner validation are outstanding. Original endpoint names are traceability references. Their historical OpenAPI compatibility has not been certified.

| Day | Scope rechecked or extended | Remaining verification or integration |
| --- | --- | --- |
| 1 | Sign-in, role invitations, revocation, firm switching and separate ACCOUNTANT and SUPPORT memberships | No interviews with three advocates and two clerks. Assumptions remain unvalidated. Identity and professional status are exercise accounts |
| 2 | PostgreSQL isolation, upload, version retention, current-version analysis, role-checked keyboard page preview and ordered assembly | Live ClamAV definitions and private object storage were not validated here. Oversized exports stay on hold for manual split review. Test restore drills and representative large scanned bundles separately |
| 3 | Page-one missing-item feedback, multiple categorized findings, default lead and delegation, one resolution line per finding, revised document and range comparison, previous approval invalidation | No scheduled future release intervals, automatic visual redline, independent resolution verification, automatic registry polling or authorised court connection. Registry decisions are deliberate manual rehearsals |
| 4 | Assignment, expiry, redacted reminders, split inventory, scanned proof gate, audit and support queue | No vendor identity verification service, live courier tracking, external email or SMS. In-app queues update on refresh. No proof of legal service |
| 5 | Role separation, transaction reference matching, signed statement comparison, component repayment, case correction statistics and aggregated return categories | No bank or payment processor, authenticated webhook, official rates, tax invoice or statutory accounting. Comparisons take a full manually entered exercise statement. No real funds or customers |
| 6 | Local worker isolation from application credentials, OCR, classification, page evidence, scoped retrieval and human review | No real-world legal corpus or independent accuracy study. English only. Capacity limits, native parser isolation, multilingual evaluation, model deployment controls and operational monitoring require additional work |

## Decisions that affect adoption

* ACCOUNTANT has the finance reviewer permissions. SUPPORT may read and resolve redacted job tickets. Admin and owner rights remain. Current role checks keep both new roles out of case work. Enrol users through the existing invitation and acceptance process.
* V6 was exercised with the existing V1–V5 migrations on PostgreSQL 16.4. It replaces the generated component check and unique initial-payment index. Inspect customized installations for renamed constraints before migrating. Use a backup before applying migrations outside a disposable test database.
* Earlier single returns remain readable. New grouped returns use the first finding as the legacy summary. Only new categorized findings appear in category totals. The count measures findings, not distinct returns.
* The app uses a local Python child per operation. There are no downloaded remote model weights or paid API calls. The current build reads native PDF text with PyMuPDF. Review dependency distribution terms and system isolation before shipping outside the training project.
* A failed, expired or stale request must be retried only after refreshing the current version. The worker cannot write party data. A person must choose the party and record a decision. Retrieval does not replace reading the original document.

## Verification map

| Path | Evidence |
| --- | --- |
| Finance upgrade | FinanceTest.limitedRolesAndTopUp checks restricted reads, pending refund denial, overpayment denial, duplicate prevention, settlement and restored dispatch and refundable balance |
| Grouped corrections | FilingTest.fullJourney checks two findings, outsider rejection, delegation, aggregate counts, ordered resolution validation and linked registration |
| PDF preview | FilingTest.scopedPagePreview checks outsider denial, invalid page, PNG type and bounds |
| Failure and freshness | FilingTest.manualPartyReviewAndIsolation and lateJobAfterCorrection exercise missing runtime, stale edits, rollback of obsolete inference, and approval invalidation |
| Search and scope | FilingTest.localIntelligence exercises the actual Python process, caching, synonym retrieval, tenant denial, server-derived selection and exclusion of old revisions |
| Corpus checks | services/intelligence/evaluate.py and holdout.py provide the individual measurements. Read the synthetic-data limits before describing them in an interview |

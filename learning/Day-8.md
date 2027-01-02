# Day 8 • Run and recover a filing platform

[Full code with line notes](Day-8-source.md) · [Day 7 exercise](Day-7.md) · [Acceptance register](trace.csv)

Run this lab only with fictional accounts, locally generated files and disposable credentials. Keep the previous Java and Python setup for the full English AI workflow. The core image deliberately disables Python inference. Native PDF tools and the scanner have separate operational needs.

## Local startup

Install Docker with Compose v2 and use Bash from the repository root. Use a fresh project volume for the following first-run example. Preserve credentials privately across restarts if you keep the volume. Changing an environment variable does not rotate a stored database credential.

~~~bash
export MIGRATOR_PASSWORD=$(openssl rand -hex 24)
export APP_PASSWORD=$(openssl rand -hex 24)
export GRAFANA_PASSWORD=$(openssl rand -hex 24)
docker compose config -q
docker compose up --build -d --wait --wait-timeout 240
docker compose ps
curl -i http://127.0.0.1:5173/v1/system/ready
docker compose run --rm definitions
~~~

The scanner updater needs outbound access to the definition service. Check the definition timestamp before trying uploads. Missing or failed scanning keeps documents quarantined. The local issuer is http://127.0.0.1:8180/realms/docket. Keycloak imports the exercise realm at startup. Sharing its network namespace with the API preserves the browser issuer URL. Both processes must use distinct ports. Keycloak development storage is disposable. Recreating identity with a retained business database can leave unreachable subjects. Keep the lab isolated.

Open http://127.0.0.1:5173 and follow the Day 7 three-account exercise. Check the Network response header X-Docket-Trace on a share request. The server makes a new UUID and sets it locally for the PostgreSQL transaction. The notice insert triggers one signal per new job. A share usually schedules two jobs. Their signals both represent creation, including the future reminder. Signals do not prove delivery to a client.

~~~bash
docker compose logs --tail=50 relay
docker compose exec -T db createdb -U postgres docket_drill
docker compose run --rm -T -e PGDATABASE=docket_drill -v "$PWD/infra/stream/drill.py:/stream/drill.py:ro" relay python drill.py
bash tests/rollback.sh
docker compose down
~~~

Create the drill database once. The drill uses session-local temporary tables and a unique Kafka topic that it removes at exit. The rollback test runs a shell double with synthetic digests. Regular shutdown retains named data volumes. The CI-only recovery and cluster scripts assume a fresh runner. Never execute the CI volume cleanup against a development project.

## What the system guarantees

1. An authorized action and its notice job commit together. PostgreSQL remains the authoritative inbox. The relay reads only the operational outbox. A failed broker cannot veto a share that has already committed.
2. Each Kafka record in docket.notice.created.v1 has a UTF-8 event UUID key and an independent trace UUID value. No identity, purpose, amount, case reference, PDF or legal text is sent. The consumer checks the exact pair before recording a receipt. The operational tables contain global timing information and must stay internal.
3. A worker claims up to 25 due rows using row locks. Other workers skip locked rows. Publication waits for acknowledgements before setting the database timestamp. A crash between these steps creates duplicate Kafka records. A unique receipt constrains the database effect to one per ID. Committing offsets after the database write covers a second crash window.
4. A replayed event is normal. A malformed or unknown event stops the consumer before offset commit. Isolate and investigate that partition before recovery. The earlier notification dead-letter queue is separate. The Kafka consumer still needs durable poison-record quarantine for production.
5. The lab has one broker, no TLS, no replicated log and no durable broker volume guarantee across recreation. Keep the broker internal. Do not use real data. An acknowledged event lost with the broker may need controlled republishing from the outbox. The application inbox can continue through that outage.

## Observe and debug

Check http://127.0.0.1:9090 for Prometheus and http://127.0.0.1:3000 for Grafana. Sign in as admin using your generated password. Open Explore and select Docket. Query up{job="relay"}, docket_unpublished, docket_unreceived, increase(docket_duplicates_total[5m]) and rate(docket_receipts_total[5m]). Counters reset on process restart. The SQL receipt count is the durable measure.

| Symptom | Check | Recovery |
| --- | --- | --- |
| User sees 404 after losing access | Compare issuer membership, assignment, case and expiry | Reauthorize only after checking the exact intended account. The gateway caches only fingerprinted assets |
| Status is UP but readiness returns 503 | Check database availability, migration and application permissions | Restore connectivity and wait for a 204. A database outage should remove traffic before it triggers restart loops |
| Unpublished count grows | Broker address, readiness and acknowledgements | Restore broker service. Unstamped rows remain eligible |
| Published but unreceived grows | Consumer group progress, log retention and poison records | Verify source UUIDs and committed receipts before any controlled replay |
| No metrics | Check the relay container and Prometheus target | Recover the process and confirm successful scrapes before clearing the incident |

Provisioning adds the Grafana data source. Dashboards, paging destinations, central log storage and end-to-end OpenTelemetry spans remain future work. The UUID implements correlation only. The per-event indexed receipt lookup is approximately O(log N). The pending index lets a small batch avoid scanning published history. The unmatched-count join can scan both entire tables. Limit retention and replace the full join with incremental metrics before sustained traffic. Database locks are held during the broker flush. Benchmark this before adding workers.

## Recovered reference contracts

The three adapters follow the original 0.1.0 payload shapes. This application additionally requires X-Firm. A session cookie and CSRF token protect user writes. See FilingTest.fullJourney for concrete requests.

| Route | Inputs and permission | Result |
| --- | --- | --- |
| GET /v1/jobs/{id} | Assigned staff, upload or packet UUID | status, progress, versionId, ordered findings. A completed check can still fail. Progress does not imply acceptance |
| POST /v1/findings/{id}/resolve | Current assigned handler, reason up to 1000 characters on one line | PENDING_REVIEW, displayed beside the original finding. Independent approval remains necessary |
| GET /v1/internal/receipts/{id} | Configured service, matching firm and bearer token, exact simulated receipt | receiptId and status only |

The service adapter defaults to disabled. Configure DOCKET_RECEIPT_FIRM and DOCKET_RECEIPT_TOKEN on the backend only, using an independent random secret of at least 32 characters. The lab supports one service scope. Use a managed service identity and rotation before wider use. Session-only access is denied. Session middleware and malformed framework-level requests can return different errors from the original contract. These adapters do not certify complete historical API compatibility.

## AWS and Kubernetes operating boundaries

The AWS module proposes private subnets in two Mumbai availability zones, a restricted database path, managed master credentials, encrypted PostgreSQL with seven days of backups, ECR and an account-wide budget. There is no public ingress or application compute. Review the estimated monthly cost independently before creating infrastructure. The proposed 50 USD input threshold is a design choice. The budget email at 80 percent is an alert, never a spending cap. The synthetic Terraform test inputs are boundary checks, not quotes.

~~~bash
terraform -chdir=infra/aws fmt -check
terraform -chdir=infra/aws init -backend=false
terraform -chdir=infra/aws validate
terraform -chdir=infra/aws test
bash infra/k8s/canary.sh > /tmp/docket-canary.yaml
kubeconform -strict -summary infra/k8s/core.yaml /tmp/docket-canary.yaml
~~~

Terraform tests use a simulated AWS provider for a credential-free plan. Do not apply from this exercise. Before staging, configure protected remote state, confirm provider checksums for your platform, review a genuine account plan, establish the restricted application role and test a restore. Deletion protection and prevent_destroy deliberately block ordinary teardown. Preserve a verified backup and choose an unused final snapshot name before an authorized retirement.

Kubernetes runs the core service in a disposable kind cluster. The CI drill uses a restored PostgreSQL copy and the application health routes. The HPA configuration requires a CPU metrics provider. The deterministic test removes it before changing the replica count. The test does not benchmark autoscaling or user throughput. A desktop deployment needs a loaded local image, namespace, database Secret and separate identity configuration. Use durable session handling, scanner definitions, TLS and shared storage before scaling a signed-in system.

The release script requires an explicit LAB_CONTEXT, a prepared canary deployment and service, a stable baseline image by digest and an immutable candidate. First check the candidate without public traffic. Then roll stable and restore its prior digest if the stable probe fails. The script never rewinds data. Use backward-compatible migrations. The automatic CI lab is separate from this opt-in release script.

## Local evidence and acceptance limits • 2 January 2027

* Java 21, Spring Boot, JUnit Console and PostgreSQL 16.4 ran all 35 tests with TEST_AI=1. All passed, none skipped. The new portal test matches two operational signals to the server trace, verifies exclusion of a private marker, checks thread cleanup and removes the issuer before a fresh download attempt. FilingTest.fullJourney also exercises all three reference routes, including wrong-firm bearer rejection.
* TypeScript and Vite passed. The Chromium journey ran locally with Keycloak 26.4.7 and the earlier synthetic clean-scanner fixture. Three accounts completed client review, bilingual display, revocation, AI review, filing, delivery, refund, reconciliation, firm switching and logout. A live scanner verdict was not tested.
* Docker Compose v2.35.1 configuration passed. Kubeconform strict validation found six valid resources, zero skipped and zero errors for the stable and generated canary files together. The injected rollback decision test passed. No public traffic was moved.
* The final local Python drill used real PostgreSQL and a Kafka 3.9.1 KRaft broker with a unique test topic. For each mode the input was 25 random events. Direct processing took 0.016 seconds for 25 receipts. First broker consumption took 3.493 seconds for 25 receipts. Interrupting after acknowledgements and replaying took 0.141 seconds for 50 deliveries and 25 receipts. These are individual observations. The first broker pass includes joining a consumer group and the replay uses a warm consumer. No comparative performance conclusion follows. The injected exception exercises rollback without killing a host.
* The environment lacked a Docker daemon and did not allow the AWS provider's local Unix socket. GitHub Actions runs the provider validation and disposable container drill separately. The cloud test uses no live account. Use the results attached to your exact commit when assessing that path.

## Earlier work checkpoint

| Day | Evidence added or rerun | Outstanding |
| --- | --- | --- |
| 1 | Three-account login, revocation and logout | Practitioner interviews and real identity verification |
| 2 | Upload job status and issuer withdrawal | Live ClamAV and private storage, broad compatibility checks, large-volume drills |
| 3 | Assigned finding response and service receipt adapter | Verified rules, automatic handover, independent disposition and court connectivity |
| 4 | Real application dispatch and proof rehearsal against synthetic data | Verified external providers and proof of service |
| 5 | Payment, refund and reconciliation regression | Official fees, verified payment callbacks and accounting sign-off |
| 6 | AI-enabled backend and browser regressions on the host | Independent corpus, language evaluation and sandboxed production model runtime |
| 7 | Correlation, redaction, membership withdrawal and portal regression | Timed practitioner research, human translation and accessibility review |
| 8 | Operational signals, infrastructure configuration, rehearsal workflow and recovery checks | Live AWS cost and teardown review, CPU-driven scaling, durable production telemetry, broker security and real digest rollback under traffic |

For interview preparation, explain why database idempotency is still required even with Kafka producer retries. Walk through the two commits, the point at which the worker can fail, and why a second delivery cannot create a second durable receipt. Demonstrate a firm change, then show the old download being denied without any cached private response.

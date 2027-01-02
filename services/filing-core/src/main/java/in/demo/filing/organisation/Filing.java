package in.demo.filing.organisation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/v1/matters/{matter}/filing")
@Transactional
class Filing {
    record Start(UUID id, String name, String kind, int size, String digest) {}
    record Build(List<UUID> order, String resolution) {}
    record Finding(String category,String note,int page) {}
    record Decision(String action, String note, int page, String category, List<Finding> extra) {}
    record Delegate(String subject) {}
    record Context(UUID firm, UUID matter, String actor, long version, Team.Role role, Rules rules, String profile) {}
    static final String RELEASE = "TG-HC-WRIT-DEMO-2026-06-v1";
    private final Matters cases;
    private final Billing billing;
    private final JdbcTemplate db;
    private final Scope scope;
    private final Team team;
    private final Vault vault;
    private final String reviewer;
    private final boolean rehearsal;

    Filing(Billing billing, Matters cases, JdbcTemplate db, Scope scope, Team team, Vault vault,
           @Value("${docket.reviewer:}") String reviewer,
           @Value("${docket.zero-fee-rehearsal:false}") boolean rehearsal) {
        this.cases = cases;
        this.billing = billing;
        this.db = db;
        this.scope = scope;
        this.team = team;
        this.vault = vault;
        this.reviewer = reviewer;
        this.rehearsal = rehearsal;
    }

    record Proposal(String profile, String source, boolean extra, java.time.LocalDate start, java.time.LocalDate end) {}
    record Entry(String kind, java.time.LocalDate date, String reference) {}
    record Rules(String release, String title, List<String> checklist) {}

    private Rules rules(UUID firm, String profile, String type) {
        boolean district = profile.equals("district-civil-demo");
        if (!district && !profile.equals("telangana-writ-demo")) throw new IllegalStateException("Unknown profile");
        String title = district ? "District civil suit" : "Telangana High Court - Civil writ";
        String release = district ? "DISTRICT-DEMO-v1" : RELEASE;
        var checklist = new ArrayList<>(List.of("PETITION","ANNEXURE"));
        if (!district) checklist.add("AFFIDAVIT");
        var active = db.queryForList("""
            select id,extra,coalesce(daterange(valid_from,valid_until,'[)') @>
            (current_timestamp at time zone 'Asia/Kolkata')::date,false) as valid from rule_revision where firm_id=? and profile=? and published is not null and retired is null
            """,firm,profile);
        if (active.size()>1 || active.size()==1 && !Boolean.TRUE.equals(active.get(0).get("valid")))
            return new Rules("PAUSED_REVIEW",title,List.of());
        if (!active.isEmpty()) {
            release += "-" + active.get(0).get("id");
            if ((boolean) active.get(0).get("extra")) checklist.add("VAKALATNAMA");
        }
        if ("SUBSEQUENT".equals(type)) {
            title += " follow-up";
            release += "-FOLLOWUP";
        }
        return new Rules(release,title,checklist);
    }

    @PostMapping("/rules")
    Map<String,UUID> propose(@RequestHeader("X-Firm") String code, @PathVariable UUID matter, Principal actor,
                             @RequestBody Proposal input) {
        var a = cases.access(code,actor);
        var detail = cases.detail(a,matter);
        if (team.role(a.firm(),a.user()) != Team.Role.OWNER || !detail.get("profile_id").equals(input.profile()))
            throw new NoSuchElementException("Assigned owner required");
        if (input.start()!=null && input.end()!=null && !input.start().isBefore(input.end()))
            throw new IllegalArgumentException("End must follow start");
        UUID id = UUID.randomUUID();
        if (db.update("""
            insert into rule_revision(firm_id,id,profile,author,source,extra,valid_from,valid_until) values (?,?,?,?,?,?,?,?) on conflict do nothing
            """,a.tenant(),id,input.profile(),a.user(),note(input.source()),input.extra(),input.start(),input.end())!=1)
            throw new IllegalStateException("Resolve pending proposal first");
        scope.log(a.tenant(),a.user(),"PROPOSE",id);
        return Map.of("id",id);
    }

    @PostMapping("/rules/{id}/{action:publish|reject}")
    Map<String,String> publish(@RequestHeader("X-Firm") String code, @PathVariable UUID matter, Principal actor,
                               @PathVariable UUID id, @PathVariable String action) {
        var a = cases.access(code,actor);
        var profile = cases.detail(a,matter).get("profile_id");
        if (team.role(a.firm(),a.user()) != Team.Role.ADVOCATE) throw new NoSuchElementException("Advocate required");
        one("select id from rule_revision where firm_id=? and id=? and profile=? and author<>? and published is null",
            a.tenant(),id,profile,a.user());
        boolean live = action.equals("publish");
        if (live) {
            if (Boolean.TRUE.equals(db.queryForObject("""
                select exists(select from packet p join matter m on p.matter_id=m.id and p.firm_id=m.firm_id
                where m.firm_id=? and m.profile_id=? and p.stage='QUEUED')
                """,Boolean.class,a.tenant(),profile))) throw new IllegalStateException("Resolve queued packets first");
            db.update("update rule_revision set retired=now() where firm_id=? and profile=? and published is not null and retired is null",
                a.tenant(),profile);
            db.update("""
                update packet p set stage='SUPERSEDED' from matter m where p.firm_id=m.firm_id and p.matter_id=m.id
                and m.firm_id=? and m.profile_id=? and p.stage in ('REVIEW','APPROVED')
                """,a.tenant(),profile);
        }
        db.update("update rule_revision set publisher=?,published=now(),retired=case when ? then null else now() end where firm_id=? and id=?",
            a.user(),live,a.tenant(),id);
        scope.log(a.tenant(),a.user(),action,id);
        return Map.of("action",action);
    }

    @PostMapping("/notes")
    Map<String,UUID> record(@RequestHeader("X-Firm") String code, @PathVariable UUID matter, Principal actor,
                            @RequestBody Entry input) {
        Context c = context(code,matter,actor);
        if (input.date()==null || !("ORDER".equals(input.kind()) || "HEARING".equals(input.kind())))
            throw new IllegalArgumentException("Select a date and event");
        UUID id = UUID.randomUUID();
        db.update("insert into matter_note(firm_id,matter_id,id,actor,kind,event_date,reference) values (?,?,?,?,?,?,?)",
            c.firm(),matter,id,c.actor(),input.kind(),input.date(),note(input.reference()));
        scope.log(c.firm(),c.actor(),input.kind(),id);
        return Map.of("id",id);
    }

    private Context context(String code, UUID matter, Principal actor) {
        var access = cases.access(code, actor);
        var detail = cases.detail(access, matter);
        if (!"OPEN".equals(detail.get("status"))) throw new IllegalStateException("Reopen the matter first");
        String profile = (String) detail.get("profile_id");
        return new Context(access.tenant(), matter, access.user(), (Long) detail.get("version"),
            team.role(access.firm(), access.user()),rules(access.tenant(),profile,(String)detail.get("filing_type")),profile);
    }

    private Map<String, Object> one(String sql, Object... args) {
        return db.queryForList(sql, args).stream().findFirst().orElseThrow();
    }

    private Map<String, Object> file(Context c, UUID id) {
        return one("select * from document_version where firm_id=? and matter_id=? and id=?", c.firm(), c.matter(), id);
    }

    private byte[] original(Map<String, Object> row) {
        if (!"READY".equals(row.get("state"))) throw new IllegalStateException("Not cleared for reading");
        return vault.read((String) row.get("storage_key"), (byte[]) row.get("data"), (String) row.get("digest"));
    }

    @GetMapping
    Map<String, Object> list(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                             Principal actor, @RequestParam(defaultValue = "") String q) {
        Context c = context(code, matter, actor);
        if (q.length() > 100) throw new IllegalArgumentException("Shorten search");
        var docs = db.queryForList("""
            select id,filename,kind,revision,digest,total,state,pages,searchable,author,
            case when state='READY' then total else octet_length(data) end as received
            from document_version where firm_id=? and matter_id=? and
            (?='' or (state='READY' and (position(lower(?) in lower(filename))>0 or
            to_tsvector('simple',search_text) @@ plainto_tsquery('simple',?))))
            order by filename,revision desc
            """, c.firm(), matter, q, q, q);
        var packets = db.queryForList("""
            select id,previous,release,manifest,digest,stage,advocate,review_note,receipt,reviewer,
            defect,defect_page,resolution,registration,created from packet
            where firm_id=? and matter_id=? order by created desc
            """, c.firm(), matter);
        return Map.of("documents", docs, "packets", packets, "role", c.role(), "rehearsal", rehearsal, "release", c.rules().release(),
            "profile",c.profile(),"checklist",c.rules().checklist(),
            "findings",db.queryForList("""
                select packet_id,ordinal,page,category,reason,assignee,reference,response from filing_finding
                where firm_id=? and matter_id=? order by packet_id,ordinal
                """,c.firm(),matter),
            "notes",db.queryForList("select kind,event_date::text,reference,actor from matter_note where firm_id=? and matter_id=? order by event_date,recorded",c.firm(),matter),
            "rules",db.queryForList("select id,source,extra,published,retired,valid_from,valid_until from rule_revision where firm_id=? and profile=? order by published desc",c.firm(),c.profile()));
    }

    @PostMapping("/uploads")
    Map<String, Object> start(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                              Principal actor, @RequestBody Start s) {
        Context c = context(code, matter, actor);
        if (s.id() == null || s.name() == null || !s.name().matches("[A-Za-z0-9_-]{1,41}\\.pdf")
                || s.size() < 1 || s.size() > 25000000 || s.digest() == null || !s.digest().matches("[0-9a-f]{64}")
                || s.kind() == null || !Set.of("PETITION","AFFIDAVIT","VAKALATNAMA","ANNEXURE").contains(s.kind()))
            throw new IllegalArgumentException("Check PDF name, category, SHA-256 and 25 MB quota");
        var previous = db.queryForList("""
            select filename,kind,total,digest,author from document_version where firm_id=? and matter_id=? and id=?
            """, c.firm(), matter, s.id());
        if (!previous.isEmpty()) {
            if (!previous.get(0).equals(Map.of("filename",s.name(),"kind",s.kind(),"total",s.size(),
                    "digest",s.digest(),"author",c.actor()))) throw new IllegalStateException("Upload ID already used");
        } else {
            db.update("""
                insert into document_version(firm_id,matter_id,id,filename,kind,revision,author,digest,total,state)
                select ?,?,?,?,?,coalesce(max(revision),0)+1,?,?,?,'UPLOADING' from document_version
                where firm_id=? and matter_id=? and filename=?
                """, c.firm(), matter, s.id(), s.name(), s.kind(), c.actor(), s.digest(), s.size(), c.firm(), matter, s.name());
            scope.log(c.firm(), c.actor(), "START_UPLOAD", s.id());
        }
        return progress(c, s.id());
    }

    private Map<String, Object> progress(Context c, UUID id) {
        return one("""
            select id,state,case when state='READY' then total else octet_length(data) end as received
            from document_version where firm_id=? and matter_id=? and id=?
            """, c.firm(), c.matter(), id);
    }

    @PutMapping(value="/uploads/{id}", consumes="application/octet-stream")
    Map<String, Object> append(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                               @PathVariable UUID id, Principal actor, @RequestParam int offset,
                               jakarta.servlet.http.HttpServletRequest request) throws IOException {
        Context c = context(code, matter, actor);
        byte[] chunk = request.getInputStream().readNBytes(1048577);
        if (chunk.length == 0 || chunk.length > 1048576) throw new IllegalArgumentException("Use 1–1048576 bytes");
        if (db.update("""
            update document_version set data=data || ? where firm_id=? and matter_id=? and id=? and author=?
            and state='UPLOADING' and octet_length(data)=? and total-octet_length(data)>=?
            """, chunk, c.firm(), matter, id, c.actor(), offset, chunk.length) != 1)
            throw new IllegalStateException("Refresh upload offset");
        return progress(c, id);
    }

    @PostMapping("/uploads/{id}/finish")
    Map<String, Object> finish(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                               @PathVariable UUID id, Principal actor) {
        Context c = context(code, matter, actor);
        var row = file(c, id);
        if (!c.actor().equals(row.get("author"))) throw new NoSuchElementException();
        if (Set.of("READY","REJECTED").contains(row.get("state"))) return progress(c, id);
        byte[] bytes = (byte[]) row.get("data");
        if (bytes.length != (int) row.get("total")) throw new IllegalStateException("Upload incomplete");
        String state = Vault.digest(bytes).equals(row.get("digest")) ? vault.scan(bytes) : "REJECTED";
        if ("CLEAN".equals(state)) {
            Papers.Check check = null;
            try { check = Papers.inspect(bytes); }
            catch (IOException | IllegalArgumentException ex) { state = "REJECTED"; }
            if (check != null) {
                String key = vault.store(c.firm() + "/" + matter + "/" + id + "/" + row.get("digest"), bytes);
                db.update("""
                    update document_version set storage_key=?,data=?,pages=?,searchable=?,search_text=?,state='READY'
                    where firm_id=? and matter_id=? and id=?
                    """, key, key == null ? bytes : new byte[0], check.pages(), check.searchable(), check.text(),
                    c.firm(), matter, id);
                db.update("""
                    update packet set stage='SUPERSEDED' where firm_id=? and matter_id=? and stage in ('REVIEW','APPROVED')
                    """, c.firm(), matter);
                state = "READY";
            }
        }
        if (!"READY".equals(state))
            db.update("update document_version set state=? where firm_id=? and matter_id=? and id=?",
                state, c.firm(), matter, id);
        scope.log(c.firm(), c.actor(), state, id);
        return progress(c, id);
    }

    private ResponseEntity<byte[]> download(byte[] bytes, String name) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).cacheControl(CacheControl.noStore())
            .header("Content-Disposition", "attachment; filename=" + name).body(bytes);
    }

    @GetMapping("/documents/{id}")
    ResponseEntity<byte[]> document(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                     @PathVariable UUID id, Principal actor) {
        var row = file(context(code, matter, actor), id);
        return download(original(row), (String) row.get("filename"));
    }

    @GetMapping("/documents/{id}/pages/{number}")
    ResponseEntity<byte[]> preview(@RequestHeader("X-Firm") String code,@PathVariable UUID matter,
                                   @PathVariable UUID id,@PathVariable int number,Principal actor) {
        Context c=context(code,matter,actor);
        var row=file(c,id);
        byte[] bytes=original(row);
        if (number<1 || number>(int)row.get("pages")) throw new IllegalArgumentException("Page outside document");
        try (var pdf=org.apache.pdfbox.Loader.loadPDF(bytes);var output=new java.io.ByteArrayOutputStream()) {
            var box=pdf.getPage(number-1).getCropBox();
            float size=Math.max(box.getWidth(),box.getHeight());
            if (!Float.isFinite(size) || size<=0) throw new IllegalArgumentException("Invalid dimensions");
            var image=new org.apache.pdfbox.rendering.PDFRenderer(pdf).renderImage(number-1,Math.min(2f,1400f/size));
            javax.imageio.ImageIO.write(image,"png",output);
            scope.log(c.firm(),c.actor(),"PREVIEW_"+number,id);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_PNG)
                .body(output.toByteArray());
        } catch (IOException error) {
            throw new IllegalStateException("Preview unavailable");
        }
    }

    private String note(String value) {
        if (value == null || value.isBlank() || value.length() > 1000)
            throw new IllegalArgumentException("Record a reason of 1–1000 characters");
        return value.strip();
    }

    static String packetDigest(String manifest, byte[] pdf) {
        return Vault.digest((manifest + Vault.digest(pdf)).getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/packets/{id}/findings/{ordinal}")
    Map<String,String> delegate(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID matter,
                                @PathVariable UUID id,@PathVariable int ordinal,@RequestBody Delegate input) {
        Context c=context(code,matter,actor);
        advocate(c);
        if (db.update("""
            update filing_finding set assignee=? where firm_id=? and matter_id=? and packet_id=? and ordinal=?
            and exists(select from assignment where firm_id=? and matter_id=? and subject=?)
            and not exists(select from packet where firm_id=? and matter_id=? and previous=? and stage<>'SUPERSEDED')
            """,input.subject(),c.firm(),matter,id,ordinal,c.firm(),matter,input.subject(),c.firm(),matter,id)!=1)
            throw new IllegalStateException("Choose an assigned user and an unresolved finding");
        scope.log(c.firm(),c.actor(),"DELEGATE_"+ordinal,id);
        return Map.of("subject",input.subject());
    }

    @PostMapping("/packets")
    ResponseEntity<Map<String, Object>> build(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                              Principal actor, @RequestBody Build input) {
        Context c = context(code, matter, actor);
        if ("PAUSED_REVIEW".equals(c.rules().release())) throw new IllegalStateException("Review rule dates before filing");
        if (input.order() == null || input.order().isEmpty() || input.order().size() > 30)
            throw new IllegalArgumentException("Choose 1–30 versions in index order");
        var prior = db.queryForList("""
            select id,stage,manifest from packet where firm_id=? and matter_id=?
            and stage in ('QUEUED','RECEIVED','RETURNED','REGISTERED') order by created desc limit 1
            """, c.firm(), matter);
        UUID previous = null;
        String resolution = null;
        if (!prior.isEmpty()) {
            if (!"RETURNED".equals(prior.get(0).get("stage"))) throw new IllegalStateException("Attempt already sent");
            previous = (UUID) prior.get(0).get("id");
            resolution = note(input.resolution());
            int count=db.queryForObject("select count(*) from filing_finding where firm_id=? and matter_id=? and packet_id=?",
                Integer.class,c.firm(),matter,previous);
            if (count>1 && resolution.lines().filter(line->!line.isBlank()).count()!=count)
                throw new IllegalArgumentException("Give one resolution line per finding in order");
        }
        var parts = new ArrayList<Papers.Part>();
        var names = new HashSet<String>();
        var kinds = new HashSet<String>();
        var manifest = new StringBuilder(c.rules().release() + "|" + matter + "|" + c.version() + "\n");
        long size = 0;
        int page = 2;
        for (UUID id : input.order()) {
            var row = file(c, id);
            String name = (String) row.get("filename");
            String kind = (String) row.get("kind");
            if (!names.add(name)) throw new IllegalArgumentException("Choose one revision per filename");
            if (!Boolean.TRUE.equals(row.get("searchable")))
                throw new IllegalStateException(name + " needs scan, text, signature or interactive-content review");
            size += (int) row.get("total");
            if (size > 100000000) throw new IllegalStateException("Over 100 MB of input");
            String label = kind + " " + name + " v" + row.get("revision");
            int last = page + (int) row.get("pages") - 1;
            manifest.append(label).append(" pp. ").append(page).append("-").append(last)
                .append(" ").append(id).append(" ").append(row.get("digest")).append("\n");
            page = last + 1;
            kinds.add(kind);
            parts.add(new Papers.Part(label, original(row)));
        }
        var missing=new ArrayList<>(c.rules().checklist());
        missing.removeAll(kinds);
        if (!missing.isEmpty()) throw new IllegalStateException("Missing from master index on page 1: "+missing);
        if (previous != null && manifest.toString().equals(prior.get(0).get("manifest")))
            throw new IllegalStateException("Choose a corrected revision or change the index");
        byte[] pdf = Papers.assemble(parts,c.rules().title());
        String digest = packetDigest(manifest.toString(),pdf);
        UUID id = UUID.randomUUID();
        db.update("update packet set stage='SUPERSEDED' where firm_id=? and matter_id=? and stage in ('REVIEW','APPROVED')",
            c.firm(), matter);
        db.update("""
            insert into packet(firm_id,matter_id,id,previous,release,manifest,digest,pdf,stage,resolution)
            values (?,?,?,?,?,?,?,?,'REVIEW',?)
            """, c.firm(), matter, id, previous, c.rules().release(), manifest.toString(), digest, pdf, resolution);
        scope.log(c.firm(), c.actor(), "ASSEMBLE", id);
        return ResponseEntity.status(201).eTag(digest).body(Map.of("id",id,"digest",digest,"manifest",manifest.toString()));
    }

    private void advocate(Context c) {
        if (c.role() != Team.Role.ADVOCATE) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    @GetMapping("/packets/{id}")
    ResponseEntity<byte[]> export(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                   @PathVariable UUID id, Principal actor) {
        Context c = context(code, matter, actor);
        advocate(c);
        var row = one("select pdf from packet where firm_id=? and matter_id=? and id=?", c.firm(), matter, id);
        return download((byte[]) row.get("pdf"), "SIMULATION-" + id + ".pdf");
    }

    @PostMapping("/packets/{id}/{action:approve|rehearse}")
    Map<String, Object> approve(@RequestHeader("X-Firm") String code, @PathVariable UUID matter, @PathVariable UUID id,
                                @PathVariable String action, Principal actor, @RequestHeader("If-Match") String tag,
                                @RequestBody(required=false) Decision decision) {
        Context c = context(code, matter, actor);
        advocate(c);
        var p = one("select stage,digest,manifest,advocate from packet where firm_id=? and matter_id=? and id=?",
            c.firm(), matter, id);
        String stage = (String) p.get("stage");
        if ("PAUSED_REVIEW".equals(c.rules().release())) throw new IllegalStateException("Review rule dates before filing");
        if (!tag.equals("\"" + p.get("digest") + "\"") || "SUPERSEDED".equals(stage)
                || !p.get("manifest").toString().startsWith(c.rules().release() + "|" + matter + "|" + c.version() + "\n"))
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED);
        if (action.equals("approve")) {
            if (!"REVIEW".equals(stage)) throw new IllegalStateException("Not in review");
            db.update("update packet set stage='APPROVED',advocate=?,review_note=? where id=? and matter_id=? and firm_id=?",
                c.actor(), note(decision == null ? null : decision.note()), id, matter, c.firm());
            stage = "APPROVED";
            billing.issue(c.firm(),matter,id,(String)p.get("manifest"));
        } else {
            if (!rehearsal || reviewer.isBlank() || !c.actor().equals(p.get("advocate")))
                throw new IllegalStateException("Only the approving advocate can use an enabled rehearsal");
            if (Set.of("QUEUED","RECEIVED","RETURNED","REGISTERED").contains(stage))
                return Map.of("stage",stage,"id",id);
            if (!"APPROVED".equals(stage)) throw new IllegalStateException("Approval required");
            billing.requireClear(c.firm(),matter,id);
            db.update("insert into filing_outbox(firm_id,matter_id,packet_id) values (?,?,?)", c.firm(), matter, id);
            db.update("update packet set stage='QUEUED' where firm_id=? and matter_id=? and id=?", c.firm(), matter, id);
            stage = "QUEUED";
        }
        scope.log(c.firm(), c.actor(), stage, id);
        return Map.of("stage",stage,"id",id);
    }

    private UUID registryFirm(String code, Principal actor) {
        if (!rehearsal || reviewer.isBlank() || !reviewer.equals(actor.getName()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var firm = one("select id,owner,archived from firm where code=? for update", code);
        UUID tenant = scope.bind(code);
        if ((boolean) firm.get("archived") || reviewer.equals(firm.get("owner")) ||
            db.queryForObject("select exists(select 1 from membership where firm_id=? and subject=?)",
                Boolean.class, tenant, reviewer)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return tenant;
    }

    @GetMapping("/packets/{id}/registry")
    ResponseEntity<byte[]> inspect(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                   @PathVariable UUID id, Principal actor) {
        UUID tenant = registryFirm(code, actor);
        var row = one("select pdf from packet where firm_id=? and matter_id=? and id=? and stage='RECEIVED'",
            tenant, matter, id);
        return download((byte[]) row.get("pdf"), "SIM-REVIEW-" + id + ".pdf");
    }

    @PostMapping("/packets/{id}/registry")
    Map<String, Object> registry(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                @PathVariable UUID id, Principal actor, @RequestBody Decision input) {
        UUID tenant = registryFirm(code, actor);
        var p = one("""
            select stage,receipt,registration,defect,defect_page,manifest from packet
            where firm_id=? and matter_id=? and id=?
            """, tenant, matter, id);
        String action = input.action();
        if ("RECEIVE".equals(action)) {
            if (p.get("receipt") != null) return p;
            if (!"QUEUED".equals(p.get("stage")) || db.update("""
                update filing_outbox set consumed=true where firm_id=? and matter_id=? and packet_id=? and not consumed
                """, tenant, matter, id) != 1) throw new IllegalStateException("No pending attempt");
            db.update("update packet set stage='RECEIVED',receipt=? where firm_id=? and matter_id=? and id=?",
                "SIM-R-" + id, tenant, matter, id);
        } else {
            boolean returned = "RETURN".equals(action);
            if (!returned && !"REGISTER".equals(action)) throw new IllegalArgumentException("Unknown decision");
            if (!returned && "REGISTERED".equals(p.get("stage"))) return p;
            if (!"RECEIVED".equals(p.get("stage"))) throw new IllegalStateException("Receipt required");
            if (returned) {
                String last = p.get("manifest").toString().stripTrailing();
                int pages = Integer.parseInt(last.substring(last.lastIndexOf(" pp. ") + 5).split(" ")[0].split("-")[1]);
                var findings=new ArrayList<Finding>();
                findings.add(new Finding(input.category()==null?"OTHER":input.category(),input.note(),input.page()));
                if (input.extra()!=null) findings.addAll(input.extra());
                if (findings.size()>20) throw new IllegalArgumentException("Use at most 20 findings");
                for (int i=0;i<findings.size();i++) {
                    var finding=findings.get(i);
                    if (finding==null || finding.page()<1 || finding.page()>pages || finding.category()==null ||
                            !Set.of("INDEX","PARTY","DOCUMENT","OTHER").contains(finding.category()))
                        throw new IllegalArgumentException("Check finding category and page");
                    db.update("""
                        insert into filing_finding(firm_id,matter_id,packet_id,ordinal,category,page,reason,assignee)
                        select firm_id,id,?,?,?,?,?,lead from matter where firm_id=? and id=?
                        """,id,i+1,finding.category(),finding.page(),note(finding.note()),tenant,matter);
                }
                db.update("""
                    update packet set stage='RETURNED',returned_at=clock_timestamp(),reviewer=?,defect=?,defect_page=?
                    where firm_id=? and matter_id=? and id=?
                    """, reviewer, note(input.note()), input.page(), tenant, matter, id);
            } else {
                db.update("""
                    update packet set stage='REGISTERED',reviewer=?,registration=?
                    where firm_id=? and matter_id=? and id=?
                    """, reviewer, "SIM-REG-" + id, tenant, matter, id);
            }
        }
        scope.log(tenant, reviewer, "SIM_" + action, id);
        return one("select stage,receipt,registration,defect,defect_page,manifest from packet where firm_id=? and matter_id=? and id=?",
            tenant, matter, id);
    }
}

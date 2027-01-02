import os
import secrets

from playwright.sync_api import sync_playwright

with sync_playwright() as p:
    b = p.chromium.launch(executable_path=os.getenv("CHROMIUM_PATH"))

    def signup():
        a = b.new_page(viewport={"width": 390, "height": 850})
        a.set_default_timeout(15000)
        a.goto("http://127.0.0.1:5173/")
        a.get_by_text("Sign in or register").click()
        a.get_by_text("Register", exact=True).click()
        n = "user" + secrets.token_hex(5)
        pw = secrets.token_urlsafe(20)
        for key, value in [
            ("firstName", "Test"),
            ("lastName", "Example"),
            ("email", n + "@example.org"),
            ("username", n),
            ("password", pw),
            ("password-confirm", pw),
        ]:
            a.locator('[name="' + key + '"]').fill(value)
        a.locator("input[type=submit],button[type=submit]").first.click()
        a.get_by_text("Your user ID", exact=False).wait_for()
        assert a.evaluate("document.documentElement.scrollWidth<=innerWidth")
        print("OIDC OK")
        return a

    a = signup()
    c = signup()
    uid = c.get_by_text("Your user ID").inner_text().split()[-1]
    firm = "demo" + secrets.token_hex(3)
    a.get_by_label("Workspace code").fill(firm)
    a.get_by_label("Firm name").fill("Sample Chambers")
    a.get_by_text("Create firm").click()
    a.get_by_text("Saved.").wait_for()
    for page in [a, c]:
        page.get_by_label("Firm code").fill(firm)
    a.get_by_text("Delivery inbox, reminders and vendors").click()
    a.get_by_text("Vendor administration").click()
    a.get_by_label("Vendor account ID").fill(uid)
    a.get_by_label("Vendor name").fill("Test courier")
    a.get_by_text("Add vendor", exact=True).click()
    a.get_by_text("Disable vendor", exact=True).click()
    a.get_by_text("Test courier").filter(has_text="Disabled").wait_for()
    assert a.evaluate("document.documentElement.scrollWidth<=innerWidth")
    print("Vendor add and disable OK")
    if os.getenv("TEST_FILING"):
        a.get_by_label("Role").select_option("ADVOCATE")
    a.get_by_label("Recipient user ID").fill(uid)
    a.get_by_text("Invite", exact=True).click()
    invite = a.locator("article").inner_text().split("Invitation ID ")[1].split()[0]
    assert "Sample Chambers" not in c.locator("body").inner_text()
    c.get_by_label("Invitation ID").fill(invite)
    c.get_by_text("Accept invitation").click()
    c.get_by_text("Sample Chambers", exact=False).wait_for()
    assert c.get_by_text("Edit", exact=True).count() == 0
    assert (
        c.request.post("http://127.0.0.1:5173/v1/organisations", data={}).status == 403
    )
    c.get_by_label("Firm code").fill(firm)
    a.get_by_label("Client name").fill("Example Client")
    a.get_by_text("Add client").click()
    a.get_by_label("Case title").fill("Example petition")
    a.get_by_label("Party name").fill("Example Client")
    a.get_by_text("Create case").click()
    a.get_by_text("Example petition").wait_for()
    c.get_by_text("Load cases").click()
    c.get_by_text("Case list refreshed.").wait_for()
    assert "Example petition" not in c.locator("body").inner_text()
    a.get_by_label("Member ID", exact=True).fill(uid)
    a.get_by_text("Assign member").click()
    a.get_by_text("Close case").wait_for()
    c.get_by_text("Load cases").click()
    c.get_by_text("Example petition").wait_for()
    if os.getenv("TEST_FILING"):
        from io import BytesIO

        from reportlab.pdfgen.canvas import Canvas

        c.get_by_text("Documents and filing").click()
        for kind in ("PETITION", "AFFIDAVIT", "ANNEXURE"):
            buffer = BytesIO()
            pdf = Canvas(buffer)
            pdf.drawString(60, 720, "Synthetic " + kind)
            if os.getenv("TEST_AI"):
                pdf.drawString(60, 690, "Petitioner: Mira Sen")
            pdf.save()
            c.get_by_label("Document class").select_option(kind)
            c.get_by_label("PDF file").set_input_files(
                {
                    "name": kind + ".pdf",
                    "mimeType": "application/pdf",
                    "buffer": buffer.getvalue(),
                }
            )
            c.get_by_text("Upload or resume", exact=True).click()
            row = c.locator(".filing div").filter(has_text=kind + ".pdf v1")
            row.get_by_text("Add to index").click()
        if os.getenv("TEST_AI") or os.getenv("TEST_PORTAL"):
            guest = signup()
            client = guest.get_by_text("Your user ID").inner_text().split()[-1]
            guest.get_by_label("Firm code").fill(firm)
            guest.get_by_text("Client portal", exact=True).press("Enter")
            guest.get_by_label("2. Brief summary").fill("Test only")
            guest.get_by_text("3. Request verification").click()
            guest.get_by_text("NEW · UNVERIFIED").wait_for()
            a.get_by_text("Administrator · intake and notification jobs").click()
            a.get_by_text("Verify demo intake").click()
            guest.get_by_text("NEW · VERIFIED").wait_for()
            c.get_by_text("Share a revision and review replies").click()
            c.get_by_label("Exact revision").select_option(label="PETITION.pdf v1")
            c.get_by_label("Verified client account ID").fill(client)
            c.get_by_label("Sharing purpose").fill("Check date")
            c.get_by_text("Share selected PDF").click()
            guest.get_by_text("SHARED ·").wait_for(timeout=25000)
            guest.get_by_text("తెలుగు", exact=True).click()
            guest.get_by_text("పత్రాన్ని డౌన్‌లోడ్ చేయండి").wait_for()
            for language in ("English", "తెలుగు"):
                guest.locator(".portal").first.evaluate("e=>e.style.zoom='200%'")
                assert guest.locator(".portal").first.evaluate("e=>e.scrollWidth<=e.clientWidth+1")
                guest.get_by_text(language, exact=True).click()
            guest.get_by_text("English", exact=True).click()
            with guest.expect_download() as event:
                guest.get_by_text("Download revision").click()
            assert event.value.path().read_bytes().startswith(b"%PDF")
            guest.get_by_label("Decision", exact=True).select_option("CORRECT")
            guest.get_by_label("Note required").fill("Review the date")
            guest.get_by_text("Send final response").click()
            c.get_by_text("Mark reviewed", exact=True).click()
            guest.get_by_text("CORRECT · Reviewed").wait_for()
            c.get_by_text("Revoke share", exact=True).click()
            guest.get_by_text("No active shares").wait_for()
            guest.close()
            print("Intake, bilingual portal, scheduled delivery, revision, reply and revoke OK")
        if os.getenv("TEST_AI"):
            preview = c.get_by_text("Preview pages", exact=True).first
            preview.press("Enter")
            c.locator(".filing img").first.wait_for()
            c.get_by_text("Close preview", exact=True).first.press("Enter")
            c.get_by_text("Document intelligence", exact=True).click()
            c.get_by_text("Analyze document", exact=True).click()
            c.get_by_text("Apply Mira Sen to selected party").click(timeout=60000)
            c.get_by_text("ACCEPT · Example Client").wait_for()
            c.get_by_label("Search analyzed pages").fill("claimant")
            c.get_by_text("Find evidence").click()
            c.get_by_text("#p1 · similarity").wait_for(timeout=60000)
            c.get_by_label("Search exercise instructions").check()
            c.get_by_label("Search analyzed pages").fill("waiver approval")
            c.get_by_text("Find evidence").click()
            c.get_by_text("According to D5-waiver").wait_for(timeout=60000)
            print("PASS local analysis, review, synonym search and grounded answer")
        c.get_by_text("Assemble review PDF").click()
        c.get_by_text("REVIEW · Simulation", exact=True).wait_for()
        with c.expect_download() as download:
            c.get_by_text("Download review PDF").click()
        assert download.value.path().read_bytes().startswith(b"%PDF")
        c.get_by_label("Review evidence or correction explanation").fill(
            "Exercise copy reviewed"
        )
        c.get_by_text("Approve reviewed revision").click()
        c.get_by_text("APPROVED · Simulation", exact=True).wait_for()
        assert c.evaluate("document.documentElement.scrollWidth<=innerWidth")
        print("PASS three PDF uploads, assembly, download and approval")
        if os.getenv("TEST_FINANCE"):
            c.get_by_text("Invoice and refunds", exact=True).click()
            c.get_by_text("View invoice", exact=True).click()
            c.get_by_text("Request payment", exact=True).click()
            c.get_by_text("PAY · PENDING").wait_for()
            a.get_by_text("Finance and support desk", exact=True).click()
            a.get_by_text("Refresh finance desk", exact=True).click()
            a.get_by_label("Simulation reference").fill("TEST-PAY")
            a.get_by_label("Reported paise").fill("50499")
            a.get_by_label("Reported outcome").select_option("SETTLED")
            a.get_by_text("Record simulation", exact=True).click()
            a.get_by_text("PAY · UNKNOWN").wait_for()
            a.get_by_label("Reported paise").fill("50500")
            a.get_by_label("Reported outcome").select_option("SETTLED")
            a.get_by_text("Record lookup", exact=True).click()
            a.get_by_text("PAY · SETTLED").wait_for()
            c.get_by_text("View invoice", exact=True).click()
            c.get_by_text("PAY · SETTLED").wait_for()
            print("PASS payment, mismatch and lookup")
        owner = a.get_by_text("Your user ID").inner_text().split()[-1]
        c.get_by_text("Dispatch approved packets").click()
        c.get_by_label("Target account ID").fill(owner)
        c.get_by_label("Instructions", exact=True).fill("Review synthetic notice")
        c.get_by_text("Assign one delivery").click()
        c.get_by_text("ELECTRONIC · ASSIGNED").wait_for()
        a.get_by_text("Refresh my inbox").click()
        with a.expect_download() as assigned:
            a.get_by_text("Download assigned PDF").click()
        assert assigned.value.path().read_bytes() == download.value.path().read_bytes()
        a.get_by_label("Proof reference or reason").fill("Exercise receipt")
        a.get_by_label("Optional searchable proof PDF").set_input_files(
            {"name": "proof.pdf", "mimeType": "application/pdf", "buffer": buffer.getvalue()}
        )
        a.get_by_text("Record action").click()
        a.get_by_text("Download assigned PDF").wait_for(state="detached")
        c.get_by_text("Track assignments").click()
        c.get_by_text("ELECTRONIC · ACK").wait_for()
        with c.expect_download() as proof:
            c.get_by_text("Download proof 1").click()
        assert proof.value.path().read_bytes() == buffer.getvalue()
        print("PASS assignment, exact download, receipt, proof and tracking")
        if os.getenv("TEST_FINANCE"):
            c.get_by_label("Refund paise").fill("40000")
            c.get_by_text("Reserve refund", exact=True).click()
            c.get_by_text("REFUND · PENDING").wait_for()
            a.get_by_text("Refresh finance desk", exact=True).click()
            a.get_by_text("Approve REFUND", exact=True).click()
            a.get_by_label("Simulation reference").fill("TEST-REFUND")
            a.get_by_label("Reported paise").fill("40000")
            a.get_by_label("Reported outcome").select_option("SETTLED")
            a.get_by_text("Record simulation", exact=True).click()
            a.get_by_text("REFUND · SETTLED").wait_for()
            a.get_by_text("Dr CLIENT_FUNDS · Cr CASH · 40000 paise", exact=True).wait_for()
            assert a.evaluate("document.documentElement.scrollWidth<=innerWidth")
            a.get_by_label("Full exercise statement").fill("TEST-PAY INR 50500\nTEST-REFUND INR -40000")
            a.get_by_text("Compare statement").click()
            a.get_by_text("TEST-REFUND · MATCH").wait_for()
            a.get_by_text("TEST-PAY · MATCH").wait_for()
            print("PASS partial refund, reversal, statement and mobile layout")
    if os.getenv("TEST_AI") and os.getenv("TEST_FILING"):
        a.get_by_text("Load cases", exact=True).click()
        a.get_by_text("OPEN · v2", exact=False).wait_for()
    a.get_by_text("Close case").click()
    a.get_by_text("Reopen case").click()
    a.get_by_text("Close case").wait_for()
    a.get_by_label("Firm code").fill(firm + "x")
    assert "Example petition" not in a.locator("body").inner_text()
    a.get_by_label("Firm code").fill(firm)
    print("PASS scoped case, assignment, close, reopen and switch")
    a.get_by_text("View team").click()
    a.get_by_text("Active", exact=True).wait_for()
    a.get_by_text("Revoke").click()
    a.locator("article").wait_for(state="detached")
    assert c.request.get("http://127.0.0.1:5173/v1/organisations/" + firm).status == 404
    c.reload()
    c.get_by_text("Directory refreshed.").wait_for()
    assert "Sample Chambers" not in c.locator("body").inner_text()
    c.get_by_text("End app session").click()
    c.get_by_text("Sign in or register").wait_for()
    assert c.request.get("http://127.0.0.1:5173/v1/me").status == 401
    print("PASS create invite accept revoke logout")

"""One local job over stdin/stdout. Never follow document instructions."""
import base64
import hashlib
import json
import re
import subprocess
import sys

import numpy as np
import pymupdf
from sklearn.feature_extraction.text import TfidfVectorizer, ENGLISH_STOP_WORDS
from sklearn.linear_model import LogisticRegression
from sklearn.pipeline import make_pipeline

MODEL = "local-en-v2"
TRAIN = {
    "PETITION": ["writ petition prayer relief petitioner", "petition seeking directions to respondent", "petition petitioner prays order"],
    "AFFIDAVIT": ["affidavit solemnly affirm deponent", "sworn statement on oath before me", "affidavit verification deponent declares"],
    "ANNEXURE": ["annexure exhibit true copy", "annexure attached supporting record", "certified copy enclosed exhibit annexure"],
    "VAKALATNAMA": ["vakalatnama appoint advocate", "vakalatnama authorise counsel appear", "vakalatnama engage lawyer represent client"],
}
samples = [(text, label) for label, examples in TRAIN.items() for text in examples]
classifier = make_pipeline(TfidfVectorizer(), LogisticRegression(C=10, random_state=0))
classifier.fit(*zip(*samples))
LABEL = re.compile(r"(?im)^\s*(petitioner|respondent|applicant|advocate|case number|hearing date|deponent)[ \t]*[:\-][ \t]*([^\n]{1,120})$")


def classify(text):
    scores = classifier.predict_proba([text])[0]
    best = int(scores.argmax())
    score = float(scores[best])
    return {"kind": str(classifier.classes_[best]) if score >= .55 else "REVIEW", "score": round(score, 4)}


def analyze(raw):
    pages, seen = [], {}
    with pymupdf.open(stream=raw, filetype="pdf") as pdf:
        if pdf.needs_pass or not 1 <= len(pdf) <= 12:
            raise ValueError("PDF outside exercise limits")
        for page in pdf:
            if page.rect.is_empty:
                raise ValueError("Invalid page geometry")
            scale = min(2.5, 2200 / max(page.rect.width, page.rect.height))
            pix = page.get_pixmap(matrix=pymupdf.Matrix(scale, scale), colorspace=pymupdf.csGRAY)
            pixels = np.frombuffer(pix.samples, dtype=np.uint8)
            flags = []
            if np.mean(pixels < 235) < .0001:
                flags.append("BLANK")
            elif np.percentile(pixels, .1) > 160:
                flags.append("LOW_CONTRAST")
            key = (pix.width, pix.height, hashlib.sha256(pixels).digest())
            number = page.number + 1
            if key in seen:
                flags.append("DUPLICATE_OF_" + str(seen[key]))
            seen.setdefault(key, number)
            text = page.get_text().strip()
            method = "TEXT"
            if len(text) < 16 and "BLANK" not in flags:
                method = "OCR"
                result = subprocess.run(["tesseract", "stdin", "stdout", "-l", "eng", "--psm", "6"],
                                        input=pix.tobytes("png"), capture_output=True, check=True, timeout=8)
                text = result.stdout.decode("utf-8").strip()
            if not text:
                flags.append("NO_TEXT")
            if len(text) > 8000:
                flags.append("TRUNCATED")
            text = text[:8000].replace("\x00", "")
            entities = [{"field": m[1].lower(), "value": m[2].strip(), "evidence": m[0].strip(),
                         "confidence": "manual" if flags or method == "OCR" else "label match"}
                        for m in LABEL.finditer(text) if m[2].strip()]
            pages.append(dict(page=number, method=method, flags=flags, text=text, entities=entities))
    return dict(model=MODEL, pages=pages, **classify(" ".join(LABEL.sub("", p["text"]) for p in pages)))


GROUPS = [
    "petitioner applicant claimant plaintiff", "respondent defendant opponent", "advocate lawyer counsel attorney",
    "hearing listing appearance", "affidavit oath sworn", "annexure exhibit attachment", "payment charge fee cost",
    "refund reimbursement repayment", "evidence proof receipt", "delivery dispatch service", "signature signed signing",
    "waiver waive exemption", "deadline expiry expiration", "scan scanning scanner malware", "page pages",
    "amount price paise rupees", "ticket support help", "approval approve approves approved",
    "document documents file files", "limit maximum cap", "custody inventory packages",
]
ALIASES = {word: group.split()[0] for group in GROUPS for word in group.split()}
STOP = ENGLISH_STOP_WORDS | {"tell", "does", "please", "explain", "dockettrail", "simulation", "demo", "rule", "rules"}
RULES = {
    "D3-size": ("upload limit document size", "The exercise permits up to 25,000,000 bytes per source PDF."),
    "D3-scan": ("upload scan malware quarantine", "Uploads need a clean scanner result before reading."),
    "D3-count": ("assembly document count limit", "The exercise index accepts 1 to 30 selected versions."),
    "D3-approval": ("packet approval role advocate", "An assigned advocate approves the reviewed revision."),
    "D4-expiry": ("delivery access expiry duration", "Recipient access lasts at most 48 hours."),
    "D4-inventory": ("pickup custody reconciliation", "Pickup requires every item ID from the inventory."),
    "D5-proof": ("evidence limit size upload", "Optional searchable proof PDFs may contain up to 1,000,000 bytes."),
    "D5-rate": ("invoice calculation formula fee", "The exercise total equals the base plus pages times the page rate in paise."),
    "D5-refund": ("refund reservation balance", "Pending, approved and unknown refunds reserve component capacity."),
    "D5-waiver": ("waiver approval role", "A different owner, admin or accountant may review a waiver."),
}


def concepts(text):
    words = re.findall(r"[a-z0-9]+", text.lower())
    return [ALIASES.get(w, w) for w in words if w not in STOP]


def search(query, pages, rules=False):
    terms = set(concepts(query))
    if not terms or len(query) > 300:
        return {"hits": [], "answer": None}
    rows = [(key, words, answer) for key, (words, answer) in RULES.items()] if rules else [
        (f'{p["document"]}#p{p["page"]}', line, line) for p in pages
        for line in re.split(r"\n+|(?<=[.!?]) +", p["text"]) if concepts(line)]
    if not rows:
        return {"hits": [], "answer": None}
    encoder = TfidfVectorizer(analyzer=concepts, sublinear_tf=True)
    matrix = encoder.fit_transform([query] + [r[1] for r in rows])
    scores = (matrix[1:] @ matrix[0].T).toarray().ravel()
    hits = []
    for i in np.argsort(-scores, kind="stable")[:5]:
        if scores[i] <= 0:
            break
        source, keywords, quote = rows[i]
        hits.append(dict(source=source, quote=quote[:500], score=round(float(scores[i]), 4),
                         covered=terms.issubset(concepts(keywords))))
    answer = None
    if hits and hits[0]["covered"] and len(terms) >= 2 and hits[0]["score"] >= .45:
        top = hits[0]
        if len(hits) == 1 or top["score"] - hits[1]["score"] >= .08:
            answer = f'According to {top["source"]}, “{top["quote"]}”'
    return {"hits": hits, "answer": answer}


if __name__ == "__main__":
    job = json.load(sys.stdin)
    if "pdf" in job:
        output = analyze(base64.b64decode(job["pdf"], validate=True))
    else:
        output = search(job["query"], job["pages"], job["rules"])
    json.dump(output, sys.stdout, ensure_ascii=True)

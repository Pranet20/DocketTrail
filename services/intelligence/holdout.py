"""Separate layout check after freezing local-en-v2. Do not fit or select thresholds on these rows."""
import json
import pymupdf
from evaluate import distance
from worker import analyze, MODEL

CASES = {
    "AFFIDAVIT": ("Declaration made under oath", "Sworn by the deponent in person"),
    "ANNEXURE": ("Supporting exhibit 47", "This attached copy belongs to the record"),
    "PETITION": ("Request for writ directions", "The petitioner seeks interim relief"),
    "VAKALATNAMA": ("Authority to represent", "I appoint counsel to appear for the client"),
}


def evaluate(scanned):
    samples = []
    for index, (label, (title, body)) in enumerate(CASES.items()):
        lines = [f"Applicant: Test Person {index}", title, body, "Hearing Date: 2027-02-08"]
        with pymupdf.open() as original, pymupdf.open() as raster:
            page = original.new_page(width=470, height=400)
            for y, line in zip([60, 127, 153, 278], lines):
                page.insert_text((45, y), line, fontname="tiro", fontsize=14)
            if scanned:
                raster.new_page(width=470, height=400).insert_image(page.rect, pixmap=page.get_pixmap(dpi=120))
            item = analyze((raster if scanned else original).tobytes())
        p = item["pages"][0]
        assert p["method"] == ("OCR" if scanned else "TEXT")
        truth = " ".join(lines)
        edits = distance(truth, " ".join(p["text"].split()))
        samples.append(dict(expected=label, predicted=item["kind"], edits=edits, chars=len(truth),
                            fields=sum(e["evidence"] in (lines[0], lines[-1]) for e in p["entities"])))
    return dict(samples=samples, correct=sum(r["predicted"] == r["expected"] for r in samples),
                cer=sum(r["edits"] for r in samples)/sum(r["chars"] for r in samples))


if __name__ == "__main__":
    print(json.dumps(dict(model=MODEL, synthetic=True, native=evaluate(False), scan=evaluate(True)), indent=2))

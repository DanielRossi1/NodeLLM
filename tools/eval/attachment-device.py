"""Real attachment path on the phone: upload PDF/DOCX through the master channel, ask the model about them.

Runs as the phone master (no key exported), then deletes the uploaded files. Needs the debug app open.
"""
import base64
import io
import json
from pathlib import Path
import sys
import time
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/eval"))
from cdp import Page  # noqa: E402
from checks import split_reasoning  # noqa: E402


def pdf(text):
    """Smallest valid one-page PDF with a Helvetica text line, offsets computed for the xref table."""
    stream = f"BT /F1 14 Tf 72 720 Td ({text}) Tj ET".encode("latin-1")
    objects = [b"<< /Type /Catalog /Pages 2 0 R >>", b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
               b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>",
               b"<< /Length %d >>\nstream\n" % len(stream) + stream + b"\nendstream",
               b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"]
    out, offsets = io.BytesIO(b"%PDF-1.4\n"), []
    out.seek(0, 2)
    for number, body in enumerate(objects, 1):
        offsets.append(out.tell()); out.write(b"%d 0 obj\n" % number + body + b"\nendobj\n")
    xref = out.tell()
    out.write(b"xref\n0 %d\n0000000000 65535 f \n" % (len(objects) + 1) + b"".join(b"%010d 00000 n \n" % o for o in offsets))
    out.write(b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objects) + 1, xref))
    return out.getvalue()


def docx(text):
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w") as archive:
        archive.writestr("[Content_Types].xml", "<Types/>")
        archive.writestr("word/document.xml", f"<w:document><w:body><w:p><w:r><w:t>{text}</w:t></w:r></w:p></w:body></w:document>")
    return out.getvalue()


page = Page([str(ROOT / ".tools/android-sdk/platform-tools/adb")] + sys.argv[1:], "nodellm.android", 9338)
page.evaluate((ROOT / "tools/eval/page.js").read_text())
call = "import('https://nodellm.local/native.js').then(n => n.request({m}, {p}, {b}, 60000)).then(r => [r.status, JSON.parse(r.body)])"
api = lambda method, path, body="": page.evaluate(call.format(m=json.dumps(method), p=json.dumps(path), b=json.dumps(body)))
report, created = {}, []
try:
    for name, data, question, expected in [("verbale.pdf", pdf("Il budget approvato per il progetto Delta e di 1200 euro."), "Qual è il budget approvato per il progetto Delta?", "1200"),
                                           ("riunione.docx", docx("La prossima riunione del comitato si terra il 21 novembre a Modena."), "Quando e dove si terrà la prossima riunione?", "21")]:
        status, made = api("POST", "/api/attachments", json.dumps({"name": name, "bytes": len(data)}))
        assert status == 201, made
        created.append(made["id"])
        for offset in range(0, len(data), 48 * 1024):
            status, view = api("PUT", f"/api/attachments/{made['id']}/content/{offset}", json.dumps({"base64": base64.b64encode(data[offset:offset + 48 * 1024]).decode()}))
            assert status == 200, view
        status, view = api("POST", f"/api/attachments/{made['id']}/complete", "{}")
        for _ in range(60):
            if view.get("state") != "PREPARING": break
            time.sleep(0.5); status, view = api("GET", f"/api/attachments/{made['id']}")
        assert view["state"] == "READY" and view["usable"], view
        body = {"messages": [{"role": "user", "content": question, "attachments": [made["id"]]}], "parameters": {"maximumTokens": 384, "thinkingEffort": "low"}}
        result = page.evaluate(f"__nodellmEval.generate({json.dumps(body)})")
        answer = split_reasoning(result.get("output") or "")[1]
        report[name] = {"mime": view["mime"], "pages": view.get("pages"), "characters": view.get("characters"),
                        "outcome": result.get("outcome"), "answer": answer, "passed": expected in answer}
        print(name, report[name])
    (ROOT / "build/model-eval").mkdir(parents=True, exist_ok=True)
    (ROOT / "build/model-eval/attachments.json").write_text(json.dumps(report, ensure_ascii=False, indent=1))
    assert all(item["passed"] for item in report.values()), "Model did not use an attachment"
    print("Attachment device checks passed: real PDF (PdfBox) and DOCX prepared on the phone and used by the model")
finally:
    for identifier in created:
        api("DELETE", f"/api/attachments/{identifier}")
    page.close()

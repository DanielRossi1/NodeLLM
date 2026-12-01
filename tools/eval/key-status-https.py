"""Real HTTPS check of the 401 reasons served by AndroidServer for an inactive client key.

Creates a temporary key through the app's master channel, pins the phone certificate against the
fingerprint the app reports, then always deletes the key permanently (forget).
"""
import hashlib
import json
from pathlib import Path
import ssl
import sys
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/eval"))
from cdp import Page  # noqa: E402

adb = [str(ROOT / ".tools/android-sdk/platform-tools/adb")] + sys.argv[1:]
page = Page(adb, "nodellm.android", 9334)
call = "import('https://nodellm.local/native.js').then(n => n.request({method}, {path}, {body})).then(r => [r.status, JSON.parse(r.body)])"


def admin(method, path, body=""):
    return page.evaluate(call.format(method=json.dumps(method), path=json.dumps(path), body=json.dumps(body)))


key_id = None
try:
    status, node = admin("GET", "/api/admin/node")
    url = node["urls"][0]
    host, port = url.removeprefix("https://").rsplit(":", 1)
    pem = ssl.get_server_certificate((host, int(port)))
    digest = hashlib.sha256(ssl.PEM_cert_to_DER_cert(pem)).hexdigest()
    assert digest.replace(":", "").lower() == node["fingerprint"].replace(":", "").lower(), "certificate does not match the app"
    context = ssl.create_default_context(cadata=pem)
    context.check_hostname = False

    def profile(secret):
        query = urllib.request.Request(url + "/api/profile", headers={"Authorization": f"Bearer {secret}"})
        try:
            with urllib.request.urlopen(query, context=context, timeout=10) as reply:
                return reply.status, None
        except urllib.error.HTTPError as error:
            return error.code, json.loads(error.read()).get("code")

    status, issued = admin("POST", "/api/admin/clients", json.dumps({"userId": "key-status-check", "priority": "LOW",
                                                                    "maximumTokens": 16, "dailyTokenLimit": 32, "expiresAt": 0}))
    assert status == 201, issued
    key_id, secret = issued["id"], issued["secret"]
    forged = secret[:-4] + ("BBBB" if secret.endswith("AAAA") else "AAAA")
    results = {"active": profile(secret)}
    admin("POST", f"/api/admin/clients/{key_id}/suspend")
    results.update(suspended=profile(secret), suspendedWrongSecret=profile(forged))
    admin("POST", f"/api/admin/clients/{key_id}/resume")
    results["resumed"] = profile(secret)
    admin("DELETE", f"/api/admin/clients/{key_id}")
    results.update(revoked=profile(secret), revokedWrongSecret=profile(forged), garbage=profile("garbage"))
    expected = {"active": (200, None), "suspended": (401, "KEY_SUSPENDED"), "suspendedWrongSecret": (401, "UNAUTHORIZED"),
                "resumed": (200, None), "revoked": (401, "KEY_REVOKED"), "revokedWrongSecret": (401, "UNAUTHORIZED"),
                "garbage": (401, "UNAUTHORIZED")}
    print(json.dumps({"url": url, "certificatePinned": True, "results": results}, indent=1))
    assert results == expected, f"unexpected: {results}"
    print("HTTPS key status checks passed: specific reasons only for the right secret, generic otherwise")
finally:
    if key_id:
        print("forget:", admin("POST", f"/api/admin/clients/{key_id}/forget")[0])
    page.close()

import base64
import hashlib
import os
import secrets
import time

import pytest
from fastapi.testclient import TestClient


@pytest.fixture()
def client(tmp_path, monkeypatch):
    monkeypatch.setenv("CANO_DB", str(tmp_path / "t.db"))
    import importlib
    import app as app_module
    importlib.reload(app_module)
    with TestClient(app_module.app) as c:
        c.mod = app_module
        yield c


def h(t):
    return hashlib.sha256(t.encode()).hexdigest()


def ct(n=16):
    return base64.b64encode(os.urandom(n)).decode()


def new_trip(client, snapshot=False):
    tid = secrets.token_urlsafe(16)
    r, w = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
    body = {"read_hash": h(r), "write_hash": h(w)}
    if snapshot:
        body["snapshot"] = {"kind": "snapshot", "ciphertext": ct()}
    res = client.put(f"/v1/trips/{tid}", json=body, headers={"Authorization": f"Bearer {w}"})
    assert res.status_code == 201, res.text
    return tid, r, w


def auth(t):
    return {"Authorization": f"Bearer {t}"}


def test_create_requires_write_proof(client):
    tid = secrets.token_urlsafe(16)
    body = {"read_hash": h("r"), "write_hash": h("w")}
    assert client.put(f"/v1/trips/{tid}", json=body).status_code == 401
    assert client.put(f"/v1/trips/{tid}", json=body, headers=auth("nope")).status_code == 401
    assert client.put(f"/v1/trips/{tid}", json=body, headers=auth("w")).status_code == 201
    # Same keys again: ok (revive/refresh), different keys: conflict.
    assert client.put(f"/v1/trips/{tid}", json=body, headers=auth("w")).status_code == 200
    other = {"read_hash": h("r2"), "write_hash": h("w")}
    assert client.put(f"/v1/trips/{tid}", json=other, headers=auth("w")).status_code == 409


def test_roles_and_kinds(client):
    tid, r, w = new_trip(client)
    url = f"/v1/trips/{tid}/ops"
    assert client.post(url, json={"ops": [{"kind": "member", "ciphertext": ct()}]}, headers=auth(r)).json()["seq"] == 1
    assert client.post(url, json={"ops": [{"kind": "content", "ciphertext": ct()}]}, headers=auth(r)).status_code == 403
    assert client.post(url, json={"ops": [{"kind": "content", "ciphertext": ct()}]}, headers=auth(w)).json()["seq"] == 2
    assert client.post(url, json={"ops": [{"kind": "bogus", "ciphertext": ct()}]}, headers=auth(w)).status_code == 400
    assert client.post(url, json={"ops": [{"kind": "member", "ciphertext": ct()}]}, headers=auth("x")).status_code == 404
    got = client.get(url, headers=auth(r)).json()
    assert got["role"] == "read" and [o["seq"] for o in got["ops"]] == [1, 2]
    assert client.get(url + "?after=1", headers=auth(w)).json()["ops"][0]["seq"] == 2


def test_snapshot_compacts_and_late_joiner_starts_there(client):
    tid, r, w = new_trip(client)
    url = f"/v1/trips/{tid}/ops"
    client.post(url, json={"ops": [{"kind": "content", "ciphertext": ct()} for _ in range(3)]}, headers=auth(w))
    client.post(url, json={"ops": [{"kind": "snapshot", "ciphertext": ct()}]}, headers=auth(w))
    client.post(url, json={"ops": [{"kind": "member", "ciphertext": ct()}]}, headers=auth(r))
    fresh = client.get(url, headers=auth(r)).json()["ops"]
    assert [(o["seq"], o["kind"]) for o in fresh] == [(4, "snapshot"), (5, "member")]
    # A client already past the snapshot only gets what is new.
    assert [o["seq"] for o in client.get(url + "?after=4", headers=auth(r)).json()["ops"]] == [5]


def test_expiry_and_revive(client):
    tid, r, w = new_trip(client, snapshot=True)
    client.mod.cleanup(now=int(time.time()) + 15 * 86400)
    assert client.get(f"/v1/trips/{tid}/ops", headers=auth(r)).status_code == 404
    body = {"read_hash": h(r), "write_hash": h(w), "snapshot": {"kind": "snapshot", "ciphertext": ct()}}
    assert client.put(f"/v1/trips/{tid}", json=body, headers=auth(w)).status_code == 201
    assert client.get(f"/v1/trips/{tid}/ops", headers=auth(r)).json()["ops"][0]["kind"] == "snapshot"


def test_limits(client):
    tid, r, w = new_trip(client)
    big = base64.b64encode(os.urandom(64 * 1024 + 1)).decode()
    assert client.post(f"/v1/trips/{tid}/ops", json={"ops": [{"kind": "content", "ciphertext": big}]}, headers=auth(w)).status_code == 413
    assert client.post(f"/v1/trips/{tid}/ops", json={"ops": [{"kind": "snapshot", "ciphertext": big}]}, headers=auth(w)).status_code == 200
    assert client.post(f"/v1/trips/{tid}/ops", json={"ops": [{"kind": "content", "ciphertext": "not base64!"}]}, headers=auth(w)).status_code == 400
    assert client.get("/v1/trips/bad id/ops").status_code in (400, 404)


def test_landing_and_assetlinks(client):
    tid, _, _ = new_trip(client)
    page = client.get(f"/j/{tid}")
    assert page.status_code == 200 and "cano://j/" in page.text
    assert client.get("/.well-known/assetlinks.json").json() == []


def test_ai_page_lifecycle(client):
    text = "# Trip\n\nInstructions æøå\n"
    res = client.post("/v1/ai", content=text.encode(), headers={"Content-Type": "text/markdown"})
    assert res.status_code == 201, res.text
    page = res.json()
    got = client.get(f"/ai/{page['id']}")
    assert got.status_code == 200 and got.text == text
    assert got.headers["x-robots-tag"].startswith("noindex")
    assert client.delete(f"/v1/ai/{page['id']}", headers={"Authorization": "Bearer wrong"}).status_code == 404
    assert client.delete(f"/v1/ai/{page['id']}", headers={"Authorization": f"Bearer {page['token']}"}).status_code == 204
    assert client.get(f"/ai/{page['id']}").status_code == 404


def test_ai_page_expires_and_limits(client):
    page = client.post("/v1/ai", content=b"hello").json()
    client.mod.cleanup(now=int(time.time()) + client.mod.AI_TTL_SECONDS + 10)
    assert client.get(f"/ai/{page['id']}").status_code == 404
    assert client.post("/v1/ai", content=b"   ").status_code == 400
    assert client.post("/v1/ai", content=b"x" * (client.mod.MAX_AI_BYTES + 1)).status_code == 413


def test_blobs(client):
    tid, r, w = new_trip(client, snapshot=True)
    blob = os.urandom(1000)
    url = f"/v1/trips/{tid}/blobs/" + secrets.token_urlsafe(16)
    assert client.put(url, content=blob, headers={"Authorization": "Bearer nope"}).status_code == 404
    assert client.put(url, content=blob, headers={"Authorization": f"Bearer {r}"}).status_code == 201
    assert client.put(url, content=blob, headers={"Authorization": f"Bearer {w}"}).status_code == 200
    got = client.get(url, headers={"Authorization": f"Bearer {w}"})
    assert got.status_code == 200 and got.content == blob
    assert client.get(url).status_code == 404
    big = f"/v1/trips/{tid}/blobs/" + secrets.token_urlsafe(16)
    assert client.put(big, content=b"x" * (client.mod.MAX_BLOB_BYTES + 1), headers={"Authorization": f"Bearer {r}"}).status_code == 413
    client.mod.cleanup(now=int(time.time()) + client.mod.TTL_SECONDS + 10)
    with client.mod.db() as conn:
        assert conn.execute("SELECT COUNT(*) FROM blobs").fetchone()[0] == 0

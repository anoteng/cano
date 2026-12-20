"""Cano sharing relay.

Stores end-to-end encrypted operation logs for shared trips. The server never sees
keys or content: it only checks bearer tokens against stored SHA-256 hashes, enforces
which envelope kinds a read or write member may append, and deletes trips 14 days
after their last activity. Photos are stored the same way, as encrypted blobs per trip.

AI pages (/ai/<id>) are the one exception: the user chooses to publish a plain-text copy
of a trip with instructions so an AI chat can read it. They are read-only, expire after
24 hours and can be withdrawn with the token returned at creation.
"""
import base64
import hashlib
import hmac
import html
import json
import os
import re
import secrets
import sqlite3
import threading
import time
from contextlib import asynccontextmanager, contextmanager

from fastapi import Depends, FastAPI, Header, HTTPException, Request
from fastapi.responses import HTMLResponse, JSONResponse, PlainTextResponse, Response
from pydantic import BaseModel, Field

DB_PATH = os.environ.get("CANO_DB", "cano.db")
TTL_SECONDS = int(os.environ.get("CANO_TTL_DAYS", "14")) * 86400
MAX_OP_BYTES = 64 * 1024
MAX_SNAPSHOT_BYTES = 2 * 1024 * 1024
MAX_TRIP_BYTES = 10 * 1024 * 1024
MAX_OPS_PER_REQUEST = 200
MAX_OPS_PER_RESPONSE = 1000
RATE_PER_MINUTE = int(os.environ.get("CANO_RATE_PER_MINUTE", "120"))
MAX_BLOB_BYTES = 2560 * 1024  # below nginx client_max_body_size 3m
MAX_TRIP_BLOB_BYTES = int(os.environ.get("CANO_TRIP_BLOB_MB", "100")) * 1024 * 1024
MAX_TOTAL_BLOB_BYTES = int(os.environ.get("CANO_TOTAL_BLOB_MB", "3000")) * 1024 * 1024
BLOB_ID = re.compile(r"^[A-Za-z0-9_-]{16,64}$")
AI_TTL_SECONDS = int(os.environ.get("CANO_AI_TTL_HOURS", "24")) * 3600
MAX_AI_BYTES = 1024 * 1024
AI_PAGES_PER_HOUR = int(os.environ.get("CANO_AI_PER_HOUR", "30"))
# SHA-256 fingerprints of the app signing certificates, comma separated, for App Links.
APP_CERT_FINGERPRINTS = [f for f in os.environ.get("CANO_APP_CERTS", "").split(",") if f]
APP_PACKAGES = ["no.noteng.cano", "no.noteng.cano.debug"]

TRIP_ID = re.compile(r"^[A-Za-z0-9_-]{22,64}$")
HASH = re.compile(r"^[0-9a-f]{64}$")
KINDS_READ = {"member"}
KINDS_WRITE = {"member", "content", "snapshot"}

SCHEMA = """
CREATE TABLE IF NOT EXISTS trips (
    id TEXT PRIMARY KEY,
    read_hash TEXT NOT NULL,
    write_hash TEXT NOT NULL,
    bytes INTEGER NOT NULL DEFAULT 0,
    created_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS ops (
    trip_id TEXT NOT NULL REFERENCES trips(id) ON DELETE CASCADE,
    seq INTEGER NOT NULL,
    kind TEXT NOT NULL,
    ciphertext TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    PRIMARY KEY (trip_id, seq)
);
CREATE INDEX IF NOT EXISTS ops_snapshot ON ops(trip_id, kind, seq);
CREATE TABLE IF NOT EXISTS blobs (
    trip_id TEXT NOT NULL REFERENCES trips(id) ON DELETE CASCADE,
    id TEXT NOT NULL,
    data BLOB NOT NULL,
    size INTEGER NOT NULL,
    created_at INTEGER NOT NULL,
    PRIMARY KEY (trip_id, id)
);
CREATE TABLE IF NOT EXISTS ai_pages (
    id TEXT PRIMARY KEY,
    token_hash TEXT NOT NULL,
    body TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL
);
"""

_lock = threading.Lock()


@contextmanager
def db():
    conn = sqlite3.connect(DB_PATH, timeout=10, isolation_level=None)
    conn.execute("PRAGMA foreign_keys = ON")
    conn.execute("PRAGMA journal_mode = WAL")
    try:
        yield conn
    finally:
        conn.close()


def init_db():
    with db() as conn:
        conn.executescript(SCHEMA)


def cleanup(now=None):
    now = now or int(time.time())
    with _lock, db() as conn:
        conn.execute("DELETE FROM trips WHERE expires_at < ?", (now,))
        conn.execute("DELETE FROM ai_pages WHERE expires_at < ?", (now,))


@asynccontextmanager
async def lifespan(_app):
    init_db()
    cleanup()
    stop = threading.Event()

    def loop():
        while not stop.wait(3600):
            cleanup()

    threading.Thread(target=loop, daemon=True).start()
    yield
    stop.set()


app = FastAPI(title="Cano relay", lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)


# ---------- rate limiting (per client IP, in memory) ----------

_buckets: dict[str, list[float]] = {}


def client_ip(request: Request) -> str:
    # Behind Cloudflare the real client is in CF-Connecting-IP; nginx sets X-Real-IP
    # (the Cloudflare edge when proxied); fall back to the socket address.
    h = request.headers
    return h.get("cf-connecting-ip") or h.get("x-real-ip") or (request.client.host if request.client else "?")


def rate_limit(request: Request):
    now = time.monotonic()
    ip = client_ip(request)
    with _lock:
        stamps = [t for t in _buckets.get(ip, []) if now - t < 60]
        if len(stamps) >= RATE_PER_MINUTE:
            raise HTTPException(429, "Too many requests")
        stamps.append(now)
        _buckets[ip] = stamps
        if len(_buckets) > 10000:
            _buckets.clear()


# ---------- auth ----------

def sha256_hex(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def bearer(authorization: str | None) -> str | None:
    if authorization and authorization.lower().startswith("bearer "):
        return authorization[7:].strip()
    return None


def role_for(trip: sqlite3.Row | tuple, token: str | None) -> str | None:
    if not token:
        return None
    h = sha256_hex(token)
    if hmac.compare_digest(h, trip[2]):
        return "write"
    if hmac.compare_digest(h, trip[1]):
        return "read"
    return None


def check_trip_id(trip_id: str):
    if not TRIP_ID.match(trip_id):
        raise HTTPException(400, "Invalid trip id")


def load_trip(conn, trip_id: str):
    row = conn.execute(
        "SELECT id, read_hash, write_hash, bytes, expires_at FROM trips WHERE id = ? AND expires_at >= ?",
        (trip_id, int(time.time())),
    ).fetchone()
    if row is None:
        # Same answer as a wrong token, so ids can't be probed.
        raise HTTPException(404, "Unknown or expired trip")
    return row


def touch(conn, trip_id: str) -> int:
    expires = int(time.time()) + TTL_SECONDS
    conn.execute("UPDATE trips SET expires_at = ? WHERE id = ?", (expires, trip_id))
    return expires


def valid_ciphertext(ct: str, kind: str) -> int:
    try:
        raw = base64.b64decode(ct, validate=True)
    except Exception:
        raise HTTPException(400, "Ciphertext must be base64")
    if len(raw) > (MAX_SNAPSHOT_BYTES if kind == "snapshot" else MAX_OP_BYTES):
        raise HTTPException(413, "Operation too large")
    return len(raw)


# ---------- models ----------

class OpIn(BaseModel):
    kind: str
    ciphertext: str


class TripIn(BaseModel):
    read_hash: str
    write_hash: str
    snapshot: OpIn | None = None


class OpsIn(BaseModel):
    ops: list[OpIn] = Field(max_length=MAX_OPS_PER_REQUEST)


def append(conn, trip, ops: list[OpIn], role: str) -> int:
    allowed = KINDS_WRITE if role == "write" else KINDS_READ
    sizes = []
    for op in ops:
        if op.kind not in KINDS_WRITE:
            raise HTTPException(400, f"Unknown kind {op.kind}")
        if op.kind not in allowed:
            raise HTTPException(403, "Read access can only add member operations")
        sizes.append(valid_ciphertext(op.ciphertext, op.kind))
    total = trip[3] + sum(sizes)
    if total > MAX_TRIP_BYTES:
        raise HTTPException(413, "Trip is full; upload a snapshot")
    seq = conn.execute("SELECT COALESCE(MAX(seq), 0) FROM ops WHERE trip_id = ?", (trip[0],)).fetchone()[0]
    now = int(time.time())
    for op, size in zip(ops, sizes):
        seq += 1
        conn.execute(
            "INSERT INTO ops (trip_id, seq, kind, ciphertext, created_at) VALUES (?, ?, ?, ?, ?)",
            (trip[0], seq, op.kind, op.ciphertext, now),
        )
        if op.kind == "snapshot":
            # Everything before a snapshot is covered by it.
            conn.execute("DELETE FROM ops WHERE trip_id = ? AND seq < ?", (trip[0], seq))
    used = conn.execute(
        "SELECT COALESCE(SUM(LENGTH(ciphertext)), 0) * 3 / 4 FROM ops WHERE trip_id = ?", (trip[0],)
    ).fetchone()[0]
    conn.execute("UPDATE trips SET bytes = ? WHERE id = ?", (used, trip[0]))
    return seq


# ---------- API ----------

@app.put("/v1/trips/{trip_id}", dependencies=[Depends(rate_limit)])
def put_trip(trip_id: str, body: TripIn, authorization: str | None = Header(None)):
    """Create a shared trip, or revive one that expired. The caller proves it holds the
    write link by sending writeAuth, which must hash to write_hash."""
    check_trip_id(trip_id)
    if not (HASH.match(body.read_hash) and HASH.match(body.write_hash)):
        raise HTTPException(400, "Hashes must be lowercase SHA-256 hex")
    token = bearer(authorization)
    if not token or not hmac.compare_digest(sha256_hex(token), body.write_hash):
        raise HTTPException(401, "writeAuth required")
    with _lock, db() as conn:
        conn.execute("BEGIN IMMEDIATE")
        try:
            now = int(time.time())
            conn.execute("DELETE FROM trips WHERE id = ? AND expires_at < ?", (trip_id, now))
            existing = conn.execute("SELECT id, read_hash, write_hash, bytes FROM trips WHERE id = ?", (trip_id,)).fetchone()
            if existing is not None:
                if role_for(existing, token) != "write":
                    raise HTTPException(404, "Unknown or expired trip")
                if existing[1] != body.read_hash or existing[2] != body.write_hash:
                    raise HTTPException(409, "Trip exists with other keys")
                created = False
            else:
                conn.execute(
                    "INSERT INTO trips (id, read_hash, write_hash, created_at, expires_at) VALUES (?, ?, ?, ?, ?)",
                    (trip_id, body.read_hash, body.write_hash, now, now + TTL_SECONDS),
                )
                created = True
            seq = None
            if body.snapshot is not None:
                if body.snapshot.kind != "snapshot":
                    raise HTTPException(400, "snapshot.kind must be snapshot")
                trip = conn.execute("SELECT id, read_hash, write_hash, bytes FROM trips WHERE id = ?", (trip_id,)).fetchone()
                seq = append(conn, trip, [body.snapshot], "write")
            expires = touch(conn, trip_id)
            conn.execute("COMMIT")
        except BaseException:
            conn.execute("ROLLBACK")
            raise
    return JSONResponse({"created": created, "seq": seq, "expires_at": expires}, status_code=201 if created else 200)


@app.post("/v1/trips/{trip_id}/ops", dependencies=[Depends(rate_limit)])
def post_ops(trip_id: str, body: OpsIn, authorization: str | None = Header(None)):
    check_trip_id(trip_id)
    if not body.ops:
        raise HTTPException(400, "No operations")
    with _lock, db() as conn:
        conn.execute("BEGIN IMMEDIATE")
        try:
            trip = load_trip(conn, trip_id)
            role = role_for(trip, bearer(authorization))
            if role is None:
                raise HTTPException(404, "Unknown or expired trip")
            seq = append(conn, trip, body.ops, role)
            expires = touch(conn, trip_id)
            conn.execute("COMMIT")
        except BaseException:
            conn.execute("ROLLBACK")
            raise
    return {"seq": seq, "expires_at": expires}


@app.get("/v1/trips/{trip_id}/ops", dependencies=[Depends(rate_limit)])
def get_ops(trip_id: str, after: int = 0, authorization: str | None = Header(None)):
    """Operations with seq > after. A client that is behind the latest snapshot gets
    that snapshot first, followed by everything after it."""
    check_trip_id(trip_id)
    with _lock, db() as conn:
        trip = load_trip(conn, trip_id)
        role = role_for(trip, bearer(authorization))
        if role is None:
            raise HTTPException(404, "Unknown or expired trip")
        snap = conn.execute(
            "SELECT MAX(seq) FROM ops WHERE trip_id = ? AND kind = 'snapshot'", (trip_id,)
        ).fetchone()[0]
        start = after
        if snap is not None and after < snap:
            start = snap - 1
        rows = conn.execute(
            "SELECT seq, kind, ciphertext FROM ops WHERE trip_id = ? AND seq > ? ORDER BY seq LIMIT ?",
            (trip_id, start, MAX_OPS_PER_RESPONSE + 1),
        ).fetchall()
        latest = conn.execute("SELECT COALESCE(MAX(seq), 0) FROM ops WHERE trip_id = ?", (trip_id,)).fetchone()[0]
        expires = touch(conn, trip_id)
    more = len(rows) > MAX_OPS_PER_RESPONSE
    rows = rows[:MAX_OPS_PER_RESPONSE]
    return {
        "role": role,
        "ops": [{"seq": s, "kind": k, "ciphertext": c} for s, k, c in rows],
        "latest": latest,
        "more": more,
        "expires_at": expires,
    }


# ---------- blobs (encrypted photos) ----------

def check_blob_id(blob_id: str):
    if not BLOB_ID.match(blob_id):
        raise HTTPException(400, "Invalid blob id")


@app.put("/v1/trips/{trip_id}/blobs/{blob_id}", dependencies=[Depends(rate_limit)])
async def put_blob(trip_id: str, blob_id: str, request: Request, authorization: str | None = Header(None)):
    """Store an encrypted blob (a photo). Any member may add one; it lives as long as the trip."""
    check_trip_id(trip_id)
    check_blob_id(blob_id)
    data = await request.body()
    if not data:
        raise HTTPException(400, "Empty")
    if len(data) > MAX_BLOB_BYTES:
        raise HTTPException(413, "Blob too large")
    with _lock, db() as conn:
        conn.execute("BEGIN IMMEDIATE")
        try:
            trip = load_trip(conn, trip_id)
            if role_for(trip, bearer(authorization)) is None:
                raise HTTPException(404, "Unknown or expired trip")
            if conn.execute("SELECT 1 FROM blobs WHERE trip_id = ? AND id = ?", (trip_id, blob_id)).fetchone():
                expires = touch(conn, trip_id)
                conn.execute("COMMIT")
                return {"created": False, "expires_at": expires}
            used = conn.execute("SELECT COALESCE(SUM(size), 0) FROM blobs WHERE trip_id = ?", (trip_id,)).fetchone()[0]
            if used + len(data) > MAX_TRIP_BLOB_BYTES:
                raise HTTPException(413, "No room for more photos in this trip")
            total = conn.execute("SELECT COALESCE(SUM(size), 0) FROM blobs").fetchone()[0]
            if total + len(data) > MAX_TOTAL_BLOB_BYTES:
                raise HTTPException(507, "The server is full; try again later")
            conn.execute(
                "INSERT INTO blobs (trip_id, id, data, size, created_at) VALUES (?, ?, ?, ?, ?)",
                (trip_id, blob_id, data, len(data), int(time.time())),
            )
            expires = touch(conn, trip_id)
            conn.execute("COMMIT")
        except BaseException:
            conn.execute("ROLLBACK")
            raise
    return JSONResponse({"created": True, "expires_at": expires}, status_code=201)


@app.get("/v1/trips/{trip_id}/blobs/{blob_id}", dependencies=[Depends(rate_limit)])
def get_blob(trip_id: str, blob_id: str, authorization: str | None = Header(None)):
    check_trip_id(trip_id)
    check_blob_id(blob_id)
    with db() as conn:
        trip = load_trip(conn, trip_id)
        if role_for(trip, bearer(authorization)) is None:
            raise HTTPException(404, "Unknown or expired trip")
        row = conn.execute("SELECT data FROM blobs WHERE trip_id = ? AND id = ?", (trip_id, blob_id)).fetchone()
    if row is None:
        raise HTTPException(404, "Unknown blob")
    return Response(row[0], media_type="application/octet-stream", headers={"Cache-Control": "no-store"})


@app.get("/healthz")
def healthz():
    return {"ok": True}


# ---------- AI pages ----------

_ai_buckets: dict[str, list[float]] = {}


def ai_rate_limit(request: Request):
    now = time.monotonic()
    ip = client_ip(request)
    with _lock:
        stamps = [t for t in _ai_buckets.get(ip, []) if now - t < 3600]
        if len(stamps) >= AI_PAGES_PER_HOUR:
            raise HTTPException(429, "Too many AI pages; try again later")
        stamps.append(now)
        _ai_buckets[ip] = stamps
        if len(_ai_buckets) > 10000:
            _ai_buckets.clear()


@app.post("/v1/ai", status_code=201, dependencies=[Depends(rate_limit), Depends(ai_rate_limit)])
async def create_ai_page(request: Request):
    """Publish a plain-text trip with instructions for an AI. Returns its id, the token
    that withdraws it, and when it expires."""
    raw = await request.body()
    if len(raw) > MAX_AI_BYTES:
        raise HTTPException(413, "Too large")
    try:
        text = raw.decode("utf-8")
    except UnicodeDecodeError:
        raise HTTPException(400, "Body must be UTF-8 text")
    if not text.strip():
        raise HTTPException(400, "Empty")
    page_id, token = secrets.token_urlsafe(16), secrets.token_urlsafe(24)
    now = int(time.time())
    with _lock, db() as conn:
        conn.execute(
            "INSERT INTO ai_pages (id, token_hash, body, created_at, expires_at) VALUES (?, ?, ?, ?, ?)",
            (page_id, sha256_hex(token), text, now, now + AI_TTL_SECONDS),
        )
    return {"id": page_id, "token": token, "expires_at": now + AI_TTL_SECONDS}


@app.get("/ai/{page_id}", dependencies=[Depends(rate_limit)])
def read_ai_page(page_id: str):
    check_trip_id(page_id)
    with db() as conn:
        row = conn.execute(
            "SELECT body FROM ai_pages WHERE id = ? AND expires_at >= ?", (page_id, int(time.time()))
        ).fetchone()
    if row is None:
        raise HTTPException(404, "This link has expired or was withdrawn.")
    return PlainTextResponse(
        row[0],
        media_type="text/markdown; charset=utf-8",
        headers={"X-Robots-Tag": "noindex, nofollow", "Cache-Control": "no-store"},
    )


@app.delete("/v1/ai/{page_id}", status_code=204, dependencies=[Depends(rate_limit)])
def delete_ai_page(page_id: str, authorization: str | None = Header(None)):
    check_trip_id(page_id)
    token = bearer(authorization)
    with _lock, db() as conn:
        row = conn.execute("SELECT token_hash FROM ai_pages WHERE id = ?", (page_id,)).fetchone()
        if row is None or not token or not hmac.compare_digest(sha256_hex(token), row[0]):
            raise HTTPException(404, "Unknown page")
        conn.execute("DELETE FROM ai_pages WHERE id = ?", (page_id,))


# ---------- links ----------

LANDING = """<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex">
<title>Cano Travel – shared trip</title>
<style>
body{{font-family:system-ui,sans-serif;max-width:32rem;margin:3rem auto;padding:0 1.25rem;color:#1d2b2c;line-height:1.5}}
h1{{color:#0F6E74;font-size:1.6rem}} a.btn{{display:inline-block;background:#0F6E74;color:#fff;padding:.7rem 1.2rem;border-radius:.6rem;text-decoration:none;margin:.3rem 0}}
small{{color:#5b6b6c}}
</style></head><body>
<h1>Someone shared a trip with you</h1>
<p>Open this link on an Android phone with <b>Cano Travel</b> installed to see the trip and vote on what to do.</p>
<p><a class="btn" id="open" href="#">Open in Cano</a></p>
<p><small>The trip is end-to-end encrypted. This server can't read it, and the key in the link never leaves your phone.</small></p>
<script>
// The key after # stays on this phone; hand it to the app through its own scheme.
document.getElementById("open").href = "cano://j/" + encodeURIComponent({trip_id}) + location.hash;
</script>
</body></html>"""


@app.get("/j/{trip_id}", response_class=HTMLResponse)
def landing(trip_id: str):
    check_trip_id(trip_id)
    return LANDING.format(trip_id=json.dumps(html.escape(trip_id)))


@app.get("/.well-known/assetlinks.json")
def assetlinks():
    return [
        {
            "relation": ["delegate_permission/common.handle_all_urls"],
            "target": {"namespace": "android_app", "package_name": pkg, "sha256_cert_fingerprints": APP_CERT_FINGERPRINTS},
        }
        for pkg in APP_PACKAGES
    ] if APP_CERT_FINGERPRINTS else []

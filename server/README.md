# Cano relay

End-to-end encrypted relay for shared trips. The design is in `../DESIGN.md` under "Offline first, optional sharing".

## Development

    python3 -m venv .venv
    .venv/bin/pip install -r requirements-dev.txt
    .venv/bin/python -m pytest -q tests
    .venv/bin/uvicorn app:app --reload --port 8640

## Production (Hetzner)

- `mkdir -p data` and `.venv/bin/pip install -r requirements.txt`
- systemd: `deploy/cano-relay.service` (uvicorn on 127.0.0.1:8640)
- nginx: `deploy/nginx-cano.conf` for `cano.noteng.no`, with a certificate from certbot
- `CANO_APP_CERTS`: the SHA-256 fingerprints of the signing certificates. Android uses them to verify App Links; without them, links open the landing page, which has an "Open in Cano" button.

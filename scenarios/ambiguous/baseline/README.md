# URL shortener

Creates short links, redirects visitors and reports clicks. Java 25, Spring Boot 4, H2, Flyway.

## Run

```bash
export SHORTENER_API_KEY="$(openssl rand -hex 24)"
./gradlew bootRun
curl -s -X POST localhost:8080/api/links -H "X-Api-Key: $SHORTENER_API_KEY" \
  -H 'Content-Type: application/json' -d '{"url":"https://example.com/a/long/path"}'
```

The service refuses to start without `SHORTENER_API_KEY`. Run the tests with `./gradlew test`.

## Configuration

| Variable | Default | Purpose |
|---|---|---|
| `SHORTENER_API_KEY` | none, required | Protects `/api/**` and `/actuator/metrics` |
| `SHORTENER_BASE_URL` | `http://localhost:8080` | Public address used in short URLs |
| `SHORTENER_DB_URL` | in-memory H2 | Use `jdbc:h2:file:./data/shortener` to keep data |

## Behaviour

- Redirects are `302` with `no-store`, so every click is counted and expiry takes effect at once.
- If a click cannot be stored, the visitor is still redirected and `shortener.clicks.dropped` increases.
- Only the referrer's host is kept. IP addresses and user agents are not stored.

- Send `"alias"` when creating a link to choose its code. A taken alias returns `409`, and stays taken after deactivation.
- `DELETE /api/links/{code}` switches a link off: it returns `410` from then on, and its statistics remain.

## Upgrading from 1.0

Migration `V2` adds `links.active` and rebuilds click totals from `click_events`, correcting earlier undercounts.
Stop the old version first: clicks it records during the rebuild may be missed. The column has a default, so 1.0 can
still run on the new schema if you need to roll back, but it would ignore deactivation.

## Limitations

- One shared API key; there are no per-user accounts or link ownership.
- Rate limits are per instance and use the direct peer address, so a proxy needs its own limit.
- H2 suits a single instance. To run several, use PostgreSQL: set `SHORTENER_DB_URL`, `SHORTENER_DB_USER` and
  `SHORTENER_DB_PASSWORD`.

The API contract is in `openapi.yaml`.

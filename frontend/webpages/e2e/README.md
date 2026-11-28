# Browser E2E (Playwright)

One spec, [`checkout.spec.js`](checkout.spec.js), drives the real app in Chromium:
log in as the demo user → open "Bayou Pelicans vs Harbor Foxes" (not queued) →
hold one seat → confirm → pay with the dev payment simulation → "Order
Confirmed!" → the ticket is on My Tickets. It runs against the Compose backend
and the CRA dev server, with no mocks.

CI runs it in the `e2e` job of [`.github/workflows/ci.yml`](../../../.github/workflows/ci.yml).
Specs live here, outside `src/`, so `npm test` (Jest) never picks them up.

## Run it locally

From the repo root, with Docker running:

```bash
# 1. A .env for the stack, only if there is none. An existing one is fine: the
#    overlay forces MailHog, Stripe off and reCAPTCHA off whatever it says. It
#    needs POSTGRES_* and a JWT_SECRET.
[ -f .env ] || cp .env.example .env    # then set JWT_SECRET (64+ characters)

# 2. Stop the dev stack first: this one uses the same host ports (8080, 5432, …).
#    Then start a separate stack: own project name, containers and database volume.
E2E="docker compose -p fairtix-e2e -f docker-compose.yml -f frontend/webpages/e2e/docker-compose.e2e.yml"
$E2E up --build -d
curl -s http://localhost:8080/actuator/health    # wait for {"status":"UP"}

# 3. Demo users (verified) and demo events.
PG_CONTAINER=fairtix-e2e-postgres bash scripts/demo-seed.sh

# 4. Run the spec. Playwright starts `npm start` on :3000 itself, or reuses one
#    already running there (outside CI).
cd frontend/webpages
npm ci
npx playwright install chromium    # once per machine
npm run e2e

# 5. Tear down, deleting the e2e database.
cd ../..
$E2E down -v
```

Each run buys one seat. The demo event allows 6 tickets per user, so after a
few runs on the same stack, reset it from the repo root:
`PG_CONTAINER=fairtix-e2e-postgres bash scripts/demo-seed.sh reset`.
The seed puts the event 7 days after the database was created, and the events
list shows only upcoming events, so a stack older than that needs `$E2E down -v`
and a fresh `up`; `reset` does not move the date.

On failure, `npx playwright show-report` opens the report; traces and
screenshots are in `test-results/`.

## What the run depends on

- **The dev profile.** Compose runs the backend with `SPRING_PROFILES_ACTIVE=dev`, the
  only profile where `fairtix.payment.allow-simulated-outcome` is true.
- **No Stripe publishable key in the dev server.** The config sets
  `REACT_APP_STRIPE_PUBLISHABLE_KEY` empty, which selects the simulated card form.
  With a reused dev server, that server's own environment wins.
- **A deterministic payment.** Card `4242 4242 4242 4242` makes `Checkout.js` send
  `simulatedOutcome: SUCCESS`, so the dev simulation's random 20% failure never applies.
- **`http://localhost:3000` exactly.** The backend's CORS and Origin checks allow it;
  `127.0.0.1:3000` is refused.
- **Verified demo users.** Checkout requires a verified email; `demo-seed.sh` sets it.

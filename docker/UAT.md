# UAT environment (pre-production)

UAT runs the same image and the same `uat` Spring profile rules as production: real Twilio Verify OTP texts
(the fake provider, OTP test numbers and test codes are refused at startup), no Swagger UI, secrets only from
`docker/.env.uat`, and the actuator on a separate port that is not reachable from the internet.

It runs in Docker on one machine (for now, your laptop) and is reachable from any network over https through an
[ngrok](https://ngrok.com) free dev domain, so a phone on mobile data can use it. It is a separate Docker project
(`cricket-auction-uat`) with its own database and storage, so it never touches the local stack's data.

| What | Where |
|---|---|
| API for phones | `https://<your-dev-domain>.ngrok-free.app` (the `NGROK_URL` in `docker/.env.uat`) |
| API on this machine | http://127.0.0.1:8180 |
| Health (this machine only) | http://127.0.0.1:8181/actuator/health |
| ngrok request log (this machine only) | http://127.0.0.1:4041 |
| Grafana dashboards (this machine only, login `admin`) | http://127.0.0.1:3001 |
| Prometheus (this machine only) | http://127.0.0.1:9091 |

PostgreSQL and MinIO are not published at all. To look inside the database:
`docker compose -f docker/docker-compose.uat.yml --env-file docker/.env.uat exec postgres psql -U cricket cricket_auction`.

## One-time setup

1. Install Docker Desktop and start it.
2. ngrok: sign up at ngrok.com (free plan, no card). In the ngrok dashboard copy
   - your **authtoken** (the "Your Authtoken" page), and
   - your free **dev domain** (the "Domains" page), for example `your-name.ngrok-free.app`.
3. Twilio: from the Twilio Console copy the Account SID, Auth Token and the Verify Service SID.
4. Create the secrets file from the template (from the repository root):
   - PowerShell: `Copy-Item docker/uat.env.example docker/.env.uat`
   - bash: `cp docker/uat.env.example docker/.env.uat`
5. Fill in every value in `docker/.env.uat`. Generate new values; never reuse the local ones:
   - `DB_PASSWORD`, `BLOB_SECRET_KEY`: any long random string.
   - `APP_JWT_SECRET`: PowerShell `[Convert]::ToBase64String((1..48 | % { Get-Random -Max 256 }))`, bash `openssl rand -base64 48`.
   - `NGROK_URL`: your dev domain with `https://` in front.
   - `GRAFANA_ADMIN_PASSWORD`: any long random string; it is the Grafana login for user `admin`.

   `docker/.env.uat` is git-ignored. Never commit it or paste it anywhere.

## Run

From the repository root, on the branch you want to test (normally `main`):

```
docker compose -f docker/docker-compose.uat.yml --env-file docker/.env.uat up -d --build
```

Check it:

1. http://127.0.0.1:8181/actuator/health shows `"status":"UP"`.
2. On your phone, with wifi off, open `https://<your-dev-domain>.ngrok-free.app/v3/api-docs` in the browser.
   ngrok's free plan shows a one-time warning page to browsers; tap **Visit Site**. You should see JSON.
   (The app is not a browser, so it never sees that page.)

3. Open http://127.0.0.1:3001 on this machine and sign in as `admin` with `GRAFANA_ADMIN_PASSWORD`. The home page is
   the **CricketAuction app activity** dashboard: users, sign-ins, OTP texts, auctions, live bidding, error logs and
   the final log of every request (the Search box filters the logs). The figures fill in within a minute of the app
   starting.

Day to day:

| Task | Command (add `-f docker/docker-compose.uat.yml --env-file docker/.env.uat` after `docker compose`) |
|---|---|
| Follow the app log | `docker compose ... logs -f app` |
| Stop (keeps data) | `docker compose ... down` |
| Deploy new code | `git pull`, then `docker compose ... up -d --build` |
| Wipe all UAT data | `docker compose ... down -v` (deletes the database and photos) |

The containers restart by themselves when Docker Desktop starts. The phone can reach UAT only while this machine is
awake, online and running Docker.

## Things to know

- Every OTP is a real text through Twilio Verify and is charged to the Twilio account.
- OTP limits are the production ones: 5 per number per hour, 10 per day, 20 per IP address per hour.
- ngrok free plan limits: 1 GB of data and 20,000 requests a month; past them ngrok returns 403 until the month resets.
- The ngrok URL stays the same across restarts, so the app build does not change.
- Grafana, Prometheus and Loki are not reachable from the internet or the tunnel (Loki is not published at all).
  Prometheus keeps 30 days of metrics and Loki 30 days of logs, each in its own volume (`down -v` deletes them with
  the rest). Logs are masked like everywhere else (no phone numbers, tokens or OTP codes).
- Moving UAT to a cloud server later: the same compose file runs there unchanged.

# ClaimFlow operations console

The standalone Angular console proxies `/api/intake`, `/api/adjudication`, and `/api/payment`
to the three local Spring services.

For local development, start the services with Docker Compose, then run:

```powershell
npm ci
npm start
```

Open http://localhost:4200. The dev-server proxy forwards API calls to the Compose-published ports.
The production Docker image serves the built application and proxies the same API paths inside the
Compose network.

Run the unit tests and production build with:

```powershell
npm test
npm run build
```

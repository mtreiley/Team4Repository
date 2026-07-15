# Requirements: Docker & Jenkins CI/CD Pipeline

## What We're Building

We're taking the Team Tetra todo app (Spring Boot backend + Angular frontend) and:
1. Packaging each part into its own Docker image
2. Wiring them together with Docker Compose so anyone can run the full stack locally
3. Setting up a Jenkins pipeline that runs tests and builds images automatically on every GitHub push

---

## The Files We Need to Create

| File | What it does |
|------|-------------|
| `todoapp/Dockerfile.backend` | Builds and runs the Spring Boot app |
| `todoapp/frontend/Dockerfile.frontend` | Builds the Angular app and serves it with Nginx |
| `todoapp/frontend/nginx.conf` | Tells Nginx how to route traffic between browser and backend |
| `docker-compose.yml` | Starts both containers together with one command |
| `Jenkinsfile` | Defines the CI/CD pipeline |

The old `dockerfile` at the repo root is broken (wrong paths) — it gets replaced by `Dockerfile.backend`.

---

## Requirements

### 1. Backend Dockerfile

**As a developer, I want a working multi-stage Dockerfile for the Spring Boot backend.**

- Uses two stages: a JDK 21 build stage (runs Gradle) and a JRE 21 runtime stage (runs the app)
- Build context is the repo root, so it copies `todoapp/` into the builder
- Runs `./gradlew bootJar -x test` to produce the fat JAR (skips tests — CI handles those separately)
- Accepts a `JAR_FILE` build arg so the JAR name can be overridden if needed
- Only the compiled JAR ends up in the final image — no source, no Gradle cache
- Exposes port 8080
- Includes a `sed` command to strip Windows CRLF from `gradlew` before running it (safety net for Windows checkouts)

---

### 2. Frontend Dockerfile

**As a developer, I want a multi-stage Dockerfile that compiles Angular and serves it with Nginx.**

- Stage 1: Node 20 — copies `package*.json`, runs `npm ci`, copies source, runs `ng build` (production)
- Stage 2: Nginx 1.27 — copies compiled assets from `dist/frontend/browser/` into `/usr/share/nginx/html/`
- Also copies `nginx.conf` into the Nginx config directory
- Final image has no Node, no TypeScript, no `node_modules`
- Exposes port 80

---

### 3. Nginx Configuration

**As a developer, I want Nginx to handle both serving the Angular app and proxying API calls.**

The key problem: the browser can't resolve `backend:8080` (that's a Docker-internal hostname). Nginx sits in the middle — the browser talks to Nginx, and Nginx forwards API calls to the backend container.

- Listens on port 80
- Any request to `/login`, `/register`, `/todo`, or `/subtask` gets proxied to `http://backend:8080`
- Everything else serves static files from `/usr/share/nginx/html/`
- Unknown paths fall back to `index.html` (required for Angular client-side routing)

---

### 4. Angular Production Environment

**As a developer, I want the Angular app to make API calls to the same origin so Nginx can proxy them.**

- `environment.ts` (production) sets `apiBaseUrl: ''` (empty string = same origin)
- This means Angular calls `/todo` instead of `http://localhost:8080/todo`
- Nginx intercepts `/todo` and forwards it to the backend — no CORS needed
- `production: true` must also be set

---

### 5. Docker Compose

**As a developer, I want to start the whole stack with `docker compose up --build`.**

- Defines `backend` and `frontend` services, each built from their respective Dockerfiles
- `frontend` uses `depends_on: backend` so it starts after the backend
- Maps `localhost:8080` → backend container port 8080
- Maps `localhost:4200` → frontend container port 80 (matches the Angular dev server URL)
- Both containers share a bridge network (`todoapp-network`) so `frontend` can reach `backend` by hostname
- Mounts a named volume `todo-data` at `/app/data/` in the backend container
- Sets `SPRING_DATASOURCE_URL=jdbc:sqlite:/app/data/todo.db` as an env var on the backend (overrides `application.properties` without touching source)

---

### 6. SQLite Data Persistence

**As a user, I don't want to lose my todos when I restart the stack.**

- The named volume `todo-data` persists the SQLite database across container restarts
- `docker compose down` (without `-v`) keeps the volume intact — data survives
- `docker compose down -v` wipes the volume (intentional fresh start)
- The backend Dockerfile must NOT bake in the source-tree `todo.db` — the volume is the only database

---

### 7. Jenkins Pipeline

**As a developer, I want a Jenkinsfile that runs tests and builds images on every push.**

Five stages in order, failing fast:

1. **Checkout** — clones the repo via SCM
2. **Backend Test** — runs `./gradlew test` from `todoapp/`, archives JUnit XML results
3. **Frontend Test** — runs `npm ci && npx vitest run` from `todoapp/frontend/`
4. **Build Backend Image** — `docker build -f todoapp/Dockerfile.backend -t todoapp-backend:${BUILD_NUMBER} .`
5. **Build Frontend Image** — `docker build -f todoapp/frontend/Dockerfile.frontend -t todoapp-frontend:${BUILD_NUMBER} todoapp/frontend/`

If either test stage fails, the image build stages are skipped entirely.

Triggered by GitHub push via webhook or SCM polling.

---

### 8. Gradle Wrapper Permissions

**As a developer, I want `./gradlew` to work inside Docker and Jenkins without permission errors.**

- `.gitattributes` enforces `eol=lf` on `gradlew` so Windows checkouts don't corrupt it with CRLF
- `gradlew` must be committed with execute permission (`chmod +x`) so Docker's Linux build environment can run it

---

### 9. Clean Images (No Build Junk)

**As a developer, I want small, clean final images that don't contain build-time files.**

| Image | Must contain | Must NOT contain |
|-------|-------------|-----------------|
| Backend | JRE 21 + `app.jar` | Gradle cache, source files, test classes, `todo.db` |
| Frontend | Nginx + compiled HTML/JS/CSS | Node.js, TypeScript source, `node_modules` |

Base images: `eclipse-temurin:21-jre-alpine` (backend), `nginx:1.27-alpine` (frontend).

---

### 10. Port Mapping

**As a developer, I want the containerised app accessible at the same URLs as the dev setup.**

- `http://localhost:4200` — Angular frontend (same as `ng serve`)
- `http://localhost:8080` — Spring Boot API (same as `./gradlew bootRun`)

No port conflicts between containers. The SQLite database is not exposed outside Docker.

# Design Document: Docker & Jenkins CI/CD Pipeline

## Overview

This feature containerizes the Team Tetra todo application — a Spring Boot 4.1.0 backend and Angular 22 frontend — into two separate Docker images, orchestrates them with Docker Compose for local Docker Desktop usage, and establishes a Jenkins CI/CD pipeline that automatically builds, tests, and packages both images when code is pushed to GitHub.

The design resolves five key concerns: correcting the existing backend Dockerfile's build context path, creating a new multi-stage frontend Dockerfile, composing both containers with proper networking and SQLite persistence, configuring the Angular environment for container-to-container communication, and defining a Jenkinsfile pipeline with discrete stages for checkout, backend test, frontend test, and Docker image builds.

---

## Architecture

```mermaid
graph TD
    subgraph "GitHub"
        GH[GitHub Repository]
    end

    subgraph "Jenkins Server"
        JK[Jenkinsfile Pipeline]
        JK --> S1[Stage: Checkout]
        S1 --> S2[Stage: Backend Test]
        S2 --> S3[Stage: Frontend Test]
        S3 --> S4[Stage: Build Backend Image]
        S4 --> S5[Stage: Build Frontend Image]
    end

    subgraph "Docker Desktop (Local)"
        DC[docker-compose.yml]
        DC --> BE[backend container\nSpring Boot :8080]
        DC --> FE[frontend container\nNginx :80 → :4200]
        BE --> VOL[(todo-data volume\ntodo.db)]
        FE -->|HTTP /api/*\nproxy_pass| BE
        NET[todoapp-network\nbridge]
        BE --- NET
        FE --- NET
    end

    GH -->|webhook / poll SCM| JK
    S4 -->|docker build| BE
    S5 -->|docker build| FE
```

---

## Sequence Diagrams

### Container Startup Flow

```mermaid
sequenceDiagram
    participant User
    participant DockerCompose
    participant BackendContainer
    participant FrontendContainer
    participant SQLiteVolume

    User->>DockerCompose: docker compose up
    DockerCompose->>BackendContainer: start (depends_on: none)
    BackendContainer->>SQLiteVolume: mount /app/data/todo.db
    BackendContainer-->>DockerCompose: healthy (port 8080 open)
    DockerCompose->>FrontendContainer: start (depends_on: backend)
    FrontendContainer-->>DockerCompose: healthy (port 80 open)
    DockerCompose-->>User: all services up
```

### Browser Request Flow (Container-to-Container)

```mermaid
sequenceDiagram
    participant Browser
    participant NginxFrontend
    participant SpringBackend

    Browser->>NginxFrontend: GET http://localhost:4200/
    NginxFrontend-->>Browser: serve index.html + JS bundle

    Browser->>NginxFrontend: POST http://localhost:4200/login
    Note over NginxFrontend: Nginx proxy_pass rule:\n/login → backend:8080/login
    NginxFrontend->>SpringBackend: POST http://backend:8080/login
    SpringBackend-->>NginxFrontend: 200 OK { token }
    NginxFrontend-->>Browser: 200 OK { token }
```

### Jenkins Pipeline Flow

```mermaid
sequenceDiagram
    participant GitHub
    participant Jenkins
    participant GradleWrapper
    participant NPM
    participant Docker

    GitHub->>Jenkins: push event (webhook or poll)
    Jenkins->>Jenkins: Stage: Checkout (git clone)
    Jenkins->>GradleWrapper: ./gradlew test (from todoapp/)
    GradleWrapper-->>Jenkins: test results (JUnit XML)
    Jenkins->>NPM: npm ci && npx vitest run (from todoapp/frontend/)
    NPM-->>Jenkins: test results
    Jenkins->>Docker: docker build -f todoapp/Dockerfile.backend
    Docker-->>Jenkins: image: todoapp-backend:${BUILD_NUMBER}
    Jenkins->>Docker: docker build -f todoapp/frontend/Dockerfile.frontend
    Docker-->>Jenkins: image: todoapp-frontend:${BUILD_NUMBER}
    Jenkins-->>GitHub: pipeline status (pass/fail)
```

---

## Components and Interfaces

### Component 1: Backend Dockerfile (`todoapp/Dockerfile.backend`)

**Purpose**: Builds the Spring Boot fat JAR inside a JDK builder stage, then copies it into a lean JRE runtime image. Fixes the original `dockerfile` at the repo root — the old file used `COPY . .` from the repo root, meaning Gradle ran without the correct `todoapp/` context and paths were wrong.

**Build context**: `Team4Repository/` (repo root), so paths must prefix `todoapp/`.

**Interface** — build command (run from repo root):
```bash
docker build -f todoapp/Dockerfile.backend -t todoapp-backend:latest .
```

**Responsibilities**:
- Stage 1 (`builder`): copy `todoapp/` source, run `./gradlew bootJar -x test`, produce JAR at `todoapp/build/libs/todoapp-0.0.1-SNAPSHOT.jar`
- Stage 2 (`runtime`): copy only the JAR, expose 8080, set `ENTRYPOINT`
- Accept a build arg `JAR_FILE` to allow the JAR name to be overridden without editing the file

---

### Component 2: Frontend Dockerfile (`todoapp/frontend/Dockerfile.frontend`)

**Purpose**: Two-stage build — Node.js stage compiles the Angular app, Nginx stage serves the resulting static bundle. Also injects Nginx reverse-proxy configuration so all API calls from the browser are transparently forwarded to the backend container by hostname, removing the need for CORS and avoiding hardcoded IPs.

**Build context**: `Team4Repository/todoapp/frontend/` — kept tight to avoid copying backend source into the Node image layer cache.

**Interface** — build command (run from `todoapp/frontend/`):
```bash
docker build -f Dockerfile.frontend -t todoapp-frontend:latest .
```

**Responsibilities**:
- Stage 1 (`node-builder`): `npm ci`, `ng build` → outputs to `dist/frontend/browser/`
- Stage 2 (`nginx`): copy static files into `/usr/share/nginx/html/`, copy `nginx.conf` into `/etc/nginx/conf.d/default.conf`
- Nginx proxy rules forward any request whose path starts with `/login`, `/register`, `/todo`, or `/subtask` to `http://backend:8080`

---

### Component 3: Nginx Configuration (`todoapp/frontend/nginx.conf`)

**Purpose**: Serve the Angular SPA and proxy API traffic to the backend container. This is the key piece that makes the Angular `environment.ts` point to the same origin (the Nginx server itself) rather than directly to `backend:8080`, which the browser cannot resolve.

**Interface**:
```nginx
server {
    listen 80;

    # Serve Angular SPA
    root /usr/share/nginx/html;
    index index.html;

    # Proxy all API calls to backend container
    location ~ ^/(login|register|todo|subtask) {
        proxy_pass http://backend:8080;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
    }

    # SPA fallback — Angular client-side routing
    location / {
        try_files $uri $uri/ /index.html;
    }
}
```

**Responsibilities**:
- Forward API routes to `backend:8080` (Docker internal DNS, resolved by the shared bridge network)
- Return `index.html` for all unmatched routes (enables Angular client-side routing)
- No CORS headers needed — browser sees a single origin

---

### Component 4: Docker Compose (`docker-compose.yml` at repo root)

**Purpose**: Orchestrate both containers for Docker Desktop, define the shared network, and mount a named volume for SQLite persistence.

**Interface**:
```yaml
services:
  backend:   # Spring Boot on port 8080
  frontend:  # Nginx on port 80, exposed as 4200 on host
volumes:
  todo-data: # named volume for SQLite file persistence
networks:
  todoapp-network:  # bridge network; both services join
```

**Responsibilities**:
- Build both images from their respective Dockerfiles
- Mount `todo-data` volume at `/app/data/` inside the backend container (Spring Boot reads `todo.db` from that path via env override)
- Expose port 4200 on the host mapped to port 80 on the frontend container
- Expose port 8080 on the host mapped to port 8080 on the backend (useful for direct API testing)
- Set `SPRING_DATASOURCE_URL=jdbc:sqlite:/app/data/todo.db` as an environment variable on the backend service to override `application.properties` without modifying source files
- Add CORS override to allow the frontend's Nginx origin: `SPRING_WEB_CORS_ALLOWED_ORIGINS=http://localhost:4200`

---

### Component 5: Angular Environment for Docker (`environment.ts` — production build)

**Purpose**: Point `apiBaseUrl` at the same origin (empty string or `/`) so all API calls go to Nginx, which then proxies to the backend. Because `ng build` defaults to production configuration, the production `environment.ts` is used inside the Docker image.

**Interface**:
```typescript
export const environment = {
  production: true,
  apiBaseUrl: ''   // empty = same-origin; Nginx proxies to backend
};
```

**Key point**: The Angular `HttpClient` services must construct URLs as `${environment.apiBaseUrl}/todo` etc. With `apiBaseUrl` as an empty string this resolves to `/todo`, which Nginx intercepts and forwards to `backend:8080/todo`.

---

### Component 6: Jenkinsfile (`Jenkinsfile` at repo root)

**Purpose**: Declarative pipeline triggered by GitHub push events. Runs backend and frontend tests in series, then builds both Docker images. Stages fail fast — later stages are skipped if earlier ones fail.

**Interface**:
```groovy
pipeline {
    agent any
    stages {
        stage('Checkout')         { ... }
        stage('Backend Test')     { ... }
        stage('Frontend Test')    { ... }
        stage('Build Backend Image')   { ... }
        stage('Build Frontend Image')  { ... }
    }
    post { always { junit '...' } }
}
```

**Responsibilities**:
- Checkout: `git checkout` (or relies on SCM step)
- Backend Test: run `./gradlew test` from `todoapp/`, archive JUnit XML results
- Frontend Test: run `npm ci && npx vitest run` from `todoapp/frontend/`
- Build Backend Image: `docker build -f todoapp/Dockerfile.backend`
- Build Frontend Image: `docker build -f todoapp/frontend/Dockerfile.frontend -t todoapp-frontend:${env.BUILD_NUMBER} todoapp/frontend/`
- Trigger: GitHub webhook to `http://<jenkins-host>/github-webhook/` or SCM polling

---

## Data Models

### SQLite Volume Mount Strategy

The `todo.db` file lives at `todoapp/todo.db` in the source tree but **must not be baked into the Docker image** (it would be overwritten on every rebuild, losing data). The solution uses a named Docker volume:

```
Host (Docker Desktop):
  named volume "todo-data"  ←→  /app/data/  (inside backend container)

Spring Boot env override:
  SPRING_DATASOURCE_URL=jdbc:sqlite:/app/data/todo.db
```

This overrides the `application.properties` value (`jdbc:sqlite:todo.db`) without touching source files. On first startup, Hibernate's `ddl-auto=update` creates the schema in the empty volume directory.

### Port Mapping Table

| Service  | Container port | Host port | Purpose                          |
|----------|---------------|-----------|----------------------------------|
| backend  | 8080          | 8080      | Direct API access / Jenkins test |
| frontend | 80            | 4200      | Browser access (matches dev URL) |

### File Placement Summary

```
Team4Repository/
├── dockerfile                        ← OLD (keep or remove; superseded by below)
├── docker-compose.yml                ← NEW: orchestrates both services
├── Jenkinsfile                       ← NEW: CI/CD pipeline
└── todoapp/
    ├── Dockerfile.backend            ← NEW: replaces repo-root dockerfile
    └── frontend/
        ├── Dockerfile.frontend       ← NEW: multi-stage Node → Nginx
        └── nginx.conf                ← NEW: SPA serving + API proxy
```

---

## Key Functions with Formal Specifications

### Backend Dockerfile — Multi-Stage Build

```dockerfile
# Stage 1: Build
FROM eclipse-temurin:21-jdk-alpine AS builder
WORKDIR /app
# Copy only the todoapp/ subdirectory (build context is repo root)
COPY todoapp/ ./todoapp/
WORKDIR /app/todoapp
RUN ./gradlew bootJar -x test

# Stage 2: Runtime
FROM eclipse-temurin:21-jre-alpine
ARG JAR_FILE=todoapp/build/libs/todoapp-0.0.1-SNAPSHOT.jar
WORKDIR /app
COPY --from=builder /app/${JAR_FILE} app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
```

**Preconditions:**
- Docker build context is `Team4Repository/` (repo root)
- `todoapp/gradlew` is executable (file permissions preserved in git via `.gitattributes`)
- `todoapp/.gitattributes` marks `gradlew` as `text eol=lf` to prevent CRLF issues on Windows

**Postconditions:**
- Final image contains only `app.jar` and JRE — no source, no Gradle cache
- `app.jar` runs Spring Boot on port 8080
- Image size is minimized by using `jre-alpine` in the runtime stage

**Loop Invariants:** N/A

---

### Frontend Dockerfile — Multi-Stage Build

```dockerfile
# Stage 1: Build Angular app
FROM node:20-alpine AS node-builder
WORKDIR /app
COPY package*.json ./
RUN npm ci
COPY . .
RUN npm run build   # ng build (production, defaultConfiguration)

# Stage 2: Serve with Nginx
FROM nginx:1.27-alpine
COPY --from=node-builder /app/dist/frontend/browser/ /usr/share/nginx/html/
COPY nginx.conf /etc/nginx/conf.d/default.conf
EXPOSE 80
```

**Preconditions:**
- Build context is `todoapp/frontend/`
- `angular.json` `defaultConfiguration` is `"production"` (confirmed — outputs to `dist/frontend/browser/`)
- `nginx.conf` exists in `todoapp/frontend/` alongside this Dockerfile
- Production `environment.ts` has `apiBaseUrl: ''`

**Postconditions:**
- Static files served from `/usr/share/nginx/html/`
- Nginx config routes `/login`, `/register`, `/todo`, `/subtask` to `http://backend:8080`
- Angular client-side routing works via `try_files $uri $uri/ /index.html`
- Image contains no Node.js, no source TypeScript — only Nginx + compiled HTML/JS/CSS

**Loop Invariants:** N/A

---

### Algorithmic Pseudocode

#### Docker Compose Startup Algorithm

```pascal
ALGORITHM composeUp(services: Map<String, ServiceConfig>)
INPUT: services (backend, frontend), named volumes, network config
OUTPUT: running stack or error

BEGIN
  // Phase 1: Create network
  network ← createBridgeNetwork("todoapp-network")

  // Phase 2: Create named volume if not exists
  volume ← ensureNamedVolume("todo-data")

  // Phase 3: Start backend first
  backendConfig ← services["backend"]
  backendContainer ← startContainer(backendConfig,
    env: { SPRING_DATASOURCE_URL: "jdbc:sqlite:/app/data/todo.db" },
    volumeMount: { volume → "/app/data" },
    network: network
  )

  WAIT UNTIL backendContainer.port(8080).isOpen()
    TIMEOUT 60s → RETURN Error("Backend failed to start")

  // Phase 4: Start frontend (depends_on backend is healthy)
  frontendConfig ← services["frontend"]
  frontendContainer ← startContainer(frontendConfig,
    portMapping: { hostPort: 4200 → containerPort: 80 },
    network: network
  )

  WAIT UNTIL frontendContainer.port(80).isOpen()
    TIMEOUT 30s → RETURN Error("Frontend failed to start")

  RETURN Success({ backend: backendContainer, frontend: frontendContainer })
END
```

**Preconditions:**
- Docker daemon is running (Docker Desktop)
- Both images are built (via `docker compose build` or Compose `build:` directives)
- Ports 8080 and 4200 are free on the host

**Postconditions:**
- Backend container is running, SQLite volume mounted at `/app/data/`
- Frontend container is running, Nginx serving on port 80 (host 4200)
- Both containers share `todoapp-network`; frontend can resolve `backend` by hostname

**Loop Invariants:** N/A

---

#### Jenkins Pipeline Stage Algorithm

```pascal
ALGORITHM runPipeline(trigger: GitPushEvent)
INPUT: trigger (branch, commit SHA)
OUTPUT: pipeline result (SUCCESS | FAILURE)

BEGIN
  // Stage 1: Checkout
  workspace ← checkoutSCM(trigger.branch)
  ASSERT workspace.contains("todoapp/") AND workspace.contains("Jenkinsfile")

  // Stage 2: Backend Test
  cd(workspace + "/todoapp")
  result ← execute("./gradlew test")
  archiveJUnitResults("build/test-results/**/*.xml")

  IF result.exitCode ≠ 0 THEN
    markPipeline(FAILURE)
    RETURN Error("Backend tests failed")
  END IF

  // Stage 3: Frontend Test
  cd(workspace + "/todoapp/frontend")
  execute("npm ci")
  result ← execute("npx vitest run")

  IF result.exitCode ≠ 0 THEN
    markPipeline(FAILURE)
    RETURN Error("Frontend tests failed")
  END IF

  // Stage 4: Build Backend Docker Image
  cd(workspace)
  result ← execute(
    "docker build -f todoapp/Dockerfile.backend " +
    "-t todoapp-backend:" + trigger.buildNumber + " ."
  )
  ASSERT result.exitCode = 0

  // Stage 5: Build Frontend Docker Image
  result ← execute(
    "docker build -f todoapp/frontend/Dockerfile.frontend " +
    "-t todoapp-frontend:" + trigger.buildNumber + " " +
    "todoapp/frontend/"
  )
  ASSERT result.exitCode = 0

  markPipeline(SUCCESS)
  RETURN Success({ backendImage: "todoapp-backend:" + trigger.buildNumber,
                   frontendImage: "todoapp-frontend:" + trigger.buildNumber })
END
```

**Preconditions:**
- Jenkins agent has Java 21, Gradle wrapper (via checkout), Node.js 20+, npm, Docker CLI all available
- `gradlew` file has executable permission in the git repo
- GitHub webhook is configured to POST to `http://<jenkins-host>:8080/github-webhook/`
- Jenkins has the Git plugin and Docker Pipeline plugin installed

**Postconditions:**
- On SUCCESS: two tagged Docker images exist on the Jenkins agent's Docker daemon
- JUnit XML test results are archived and visible in the Jenkins UI
- Pipeline status is reported back to GitHub commit status API (if GitHub plugin configured)

**Loop Invariants:** Each stage executes only once per build; pipeline state is monotonically either RUNNING → SUCCESS or RUNNING → FAILURE

---

## Example Usage

### Running the full stack locally with Docker Compose

```bash
# From repo root (Team4Repository/)
# Build all images and start stack
docker compose up --build

# Access the app
# Browser: http://localhost:4200
# API direct: http://localhost:8080

# Stop and remove containers (data volume persists)
docker compose down

# Stop AND delete the SQLite volume (data loss — fresh start)
docker compose down -v
```

### Building images individually

```bash
# Backend — from repo root
docker build -f todoapp/Dockerfile.backend -t todoapp-backend:latest .

# Frontend — from todoapp/frontend/
docker build -f Dockerfile.frontend -t todoapp-frontend:latest .
```

### Triggering Jenkins manually

```bash
# If Jenkins is running locally on port 8080 (Jenkins port conflicts with backend)
# Recommendation: run Jenkins on port 9090
# In Jenkins UI: Dashboard → your-job → Build Now

# Or via CLI with the Jenkins CLI jar
java -jar jenkins-cli.jar -s http://localhost:9090/ build todoapp-pipeline
```

### Verifying container networking

```bash
# Check both containers are on the same network
docker network inspect todoapp-network

# Test backend reachable from frontend container
docker exec -it <frontend-container-id> wget -qO- http://backend:8080/login

# Check SQLite volume contents
docker volume inspect todo-data
```

---

## Correctness Properties

*A property is a characteristic or behavior that should hold true across all valid executions of a system — essentially, a formal statement about what the system should do. Properties serve as the bridge between human-readable specifications and machine-verifiable correctness guarantees.*

### Property 1: SQLite data survives container restart

For any set of records written to `todo.db` during a running stack session, executing `docker compose down` (without `-v`) followed by `docker compose up` must produce a new Backend_Container in which all those records are still readable. The Todo_Volume must outlive individual container lifecycles.

**Validates: Requirements 5.8, 6.2**

---

### Property 2: Nginx proxies all API paths to the backend

For every path `p` in `{/login, /register, /todo, /subtask}` and every HTTP method `m` in `{GET, POST, PUT, DELETE}`, a request sent to `http://localhost:4200{p}` must be forwarded by the Nginx_Config to `http://backend:8080{p}` with the original `Host` and `X-Real-IP` headers preserved.

**Validates: Requirements 3.1**

---

### Property 3: Non-API paths always return index.html

For any Angular route path `r` that does not begin with an API_Prefix (`/login`, `/register`, `/todo`, `/subtask`), a `GET` request to `http://localhost:4200{r}` must receive `index.html` with HTTP 200, enabling Angular client-side routing to function correctly on page refresh or direct URL navigation.

**Validates: Requirements 3.2**

---

### Property 4: Backend image contains only JRE and JAR

For any build of the Backend_Dockerfile, the final runtime image must contain only the JRE (`eclipse-temurin:21-jre-alpine`) and the compiled `app.jar`. The image must not contain Gradle cache directories, test source files, Spring Boot source files, or the source-tree `todo.db`.

**Validates: Requirements 9.1, 6.3**

---

### Property 5: Frontend image contains only Nginx and compiled assets

For any build of the Frontend_Dockerfile, the final Nginx image must contain only the Nginx server (`nginx:1.27-alpine`) and the compiled HTML, JavaScript, and CSS assets in `/usr/share/nginx/html/`. The image must not contain Node.js, TypeScript source files, or `node_modules`.

**Validates: Requirements 9.2**

---

### Property 6: Test failures block all subsequent image-build stages

For any pipeline run in which either the Backend Test stage or the Frontend Test stage exits with a non-zero code, none of the Docker image build stages (Build Backend Image, Build Frontend Image) must execute. Test failures must always prevent production of new Docker images.

**Validates: Requirements 7.5, 7.6**

---

## Error Handling

### Error Scenario 1: Gradle wrapper CRLF on Windows

**Condition**: Developer checks out the repo on Windows; `gradlew` gets CRLF line endings; Docker builder stage fails with `/bin/sh: ./gradlew: not found` or `bad interpreter` error.

**Response**: Dockerfile builder stage adds `RUN sed -i 's/\r//' gradlew` before the `RUN ./gradlew` line as a safety net. Primary fix is ensuring `.gitattributes` enforces `eol=lf` on `gradlew`.

**Recovery**: Re-run `docker build`; the `sed` strip ensures it succeeds regardless of checkout environment.

---

### Error Scenario 2: SQLite file locked between restarts

**Condition**: Backend container stopped uncleanly; SQLite WAL journal file left in volume; new container fails to acquire lock on startup.

**Response**: Spring Boot with `ddl-auto=update` will retry on startup. If lock persists, running `docker compose down && docker compose up` (not `-v`) clears the container process but keeps the volume, releasing the OS-level file lock.

**Recovery**: Document in README. As a last resort, `docker compose exec backend rm /app/data/todo.db-wal /app/data/todo.db-shm` while the container is running clears the WAL files without data loss.

---

### Error Scenario 3: Angular API calls fail in container (CORS / wrong URL)

**Condition**: Production `environment.ts` still has `apiBaseUrl: 'http://localhost:8080'` instead of `''`. Browser sends requests directly to `localhost:8080` but the backend container has no CORS header for that origin in the containerized context.

**Response**: Nginx proxy approach eliminates CORS entirely — all requests are same-origin. The correct `environment.ts` with `apiBaseUrl: ''` must be committed before building the frontend image.

**Recovery**: Update `environment.ts`, rebuild the frontend image, restart: `docker compose up --build frontend`.

---

### Error Scenario 4: Port conflict with Jenkins (both on 8080)

**Condition**: Jenkins defaults to port 8080; so does the Spring Boot backend — they cannot both bind 8080 on the same host.

**Response**: Run Jenkins on a different port (e.g., 9090) by setting `--httpPort=9090` in the Jenkins startup command or modifying `jenkins.xml`.

**Recovery**: `java -jar jenkins.war --httpPort=9090` or configure the Jenkins Docker container with `-p 9090:8080`.

---

### Error Scenario 5: Jenkins Docker builds fail — "docker: command not found"

**Condition**: Jenkins agent does not have Docker CLI installed, or the Jenkins process user does not have permission to access the Docker socket.

**Response**: On Linux: add the `jenkins` user to the `docker` group (`sudo usermod -aG docker jenkins`). On Docker Desktop (Windows/Mac): ensure the Jenkins agent runs inside Docker with the Docker socket mounted, or install Docker CLI on the agent.

**Recovery**: Restart Jenkins after adding group membership. Verify with `docker ps` from within the Jenkins agent context.

---

## Testing Strategy

### Unit Testing Approach

Backend unit and integration tests run via Gradle's test task. The existing test suite (JUnit 5, REST Assured, Cucumber) already uses H2 in-memory database via `test.properties`, so the SQLite volume is irrelevant during tests — this is by design and requires no changes.

Frontend unit tests use Vitest. The `npx vitest run` command (not watch mode) is used in CI to ensure single-pass execution.

### Property-Based Testing Approach

Not applicable for this infrastructure feature. The correctness properties listed above are verified through integration smoke tests after `docker compose up`:

- `curl http://localhost:4200/` → 200 + HTML
- `curl -X POST http://localhost:4200/login` → 401 (reaches backend, not a 404)
- `curl http://localhost:4200/dashboard` → 200 + `index.html` (SPA routing)

**Property Test Library**: N/A (infrastructure validation via smoke test scripts)

### Integration Testing Approach

The Jenkins pipeline serves as the integration test gate. All stages must pass before images are considered valid. Optionally, a `post-deploy` smoke test stage can be added to the Jenkinsfile that runs `docker compose up -d`, waits for health, runs curl checks, then `docker compose down`.

---

## Performance Considerations

- **Layer caching in backend Dockerfile**: Copy `todoapp/` in one `COPY` instruction. Gradle's own build cache inside the container is not persistent across `docker build` runs by default — consider using `--mount=type=cache` (BuildKit) for the Gradle cache directory (`/root/.gradle`) to speed up repeated builds.

- **Layer caching in frontend Dockerfile**: Copy `package*.json` first and run `npm ci` before copying source. This way, the expensive `node_modules` install layer is only invalidated when dependencies change, not on every source code change.

- **Jenkins workspace cleanup**: Use `cleanWs()` in the Jenkinsfile `post { always { ... } }` block to avoid stale build artifacts accumulating on the agent across builds.

- **Alpine base images**: Both Dockerfiles use Alpine variants (`eclipse-temurin:21-jre-alpine`, `node:20-alpine`, `nginx:1.27-alpine`) to minimize image size and pull time.

---

## Security Considerations

- **No secrets in images**: The JWT signing secret is read from `application.properties` at runtime. In production the secret should be injected as an environment variable (`SPRING_SECURITY_JWT_SECRET` or similar) rather than baked into the image. This design uses Docker Compose environment variables for the datasource URL — the same pattern applies to secrets.

- **Non-root users**: Both final images should run as non-root. For the JRE image, add `RUN addgroup -S appgroup && adduser -S appuser -G appgroup` and `USER appuser`. For Nginx, the `nginx:alpine` image already drops privileges for worker processes.

- **`.dockerignore` files**: Place `.dockerignore` files alongside each Dockerfile to exclude `.git`, `node_modules`, `build/`, `.angular/cache`, and `todo.db` (the source-tree copy) from the build context. This prevents accidental data leakage and speeds up builds.

- **SQLite not exposed externally**: The `todo-data` volume is only accessible inside the Docker network. No database port is exposed to the host.

---

## Dependencies

| Component | Image / Tool | Version | Notes |
|-----------|-------------|---------|-------|
| Backend runtime | `eclipse-temurin` | `21-jre-alpine` | JRE only in final stage |
| Backend builder | `eclipse-temurin` | `21-jdk-alpine` | JDK needed for Gradle |
| Frontend builder | `node` | `20-alpine` | LTS; compatible with npm 10.x |
| Frontend server | `nginx` | `1.27-alpine` | Stable Alpine variant |
| Docker Compose | Docker Desktop built-in | v2 (`docker compose`) | Use `docker compose` not `docker-compose` |
| Jenkins | `jenkins/jenkins` | `lts-jdk21` | If running Jenkins in Docker |
| Jenkins plugins | Git Plugin, Docker Pipeline | latest | Required for pipeline stages |
| GitHub integration | GitHub plugin or SCM polling | — | Webhook or `pollSCM('H/5 * * * *')` |

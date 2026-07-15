# Implementation Plan: Docker & Jenkins CI/CD Pipeline

## Overview

Containerize the Team Tetra todo app (Spring Boot 4.1.0 + Angular 22), wire both containers together with Docker Compose, and set up a Jenkins declarative pipeline that runs tests and builds images on every push. Tasks follow the order in the feature summary: fix line endings → backend Dockerfile → Nginx config → Angular environment → frontend Dockerfile → Docker Compose → Jenkinsfile → .dockerignore files → smoke test.

All commands use **Bash syntax** (Git Bash). Build context for the backend Dockerfile is the repo root (`Team4Repository/`); build context for the frontend Dockerfile is `todoapp/frontend/`.

---

## Tasks

- [x] 1. Fix `.gitattributes` to enforce LF on `gradlew`
  - Open `todoapp/.gitattributes` and confirm (or add) the rule `gradlew text eol=lf`
  - Verify that `*.sh` and `gradlew` are covered; `*.bat` should stay `eol=crlf`
  - Commit the file so the LF rule is in git history before any Docker build runs
  - _Requirements: 8.1_

- [x] 2. Create `todoapp/Dockerfile.backend`
  - [x] 2.1 Write the builder stage
    - Base image: `eclipse-temurin:21-jdk-alpine`, named `builder`
    - `WORKDIR /app`
    - `COPY todoapp/ ./todoapp/` — copies only the backend subtree (build context is repo root)
    - `WORKDIR /app/todoapp`
    - Strip CRLF safety net: `RUN sed -i 's/\r//' gradlew`
    - `RUN ./gradlew bootJar -x test`
    - _Requirements: 1.1, 1.2, 1.3, 1.4, 8.1_
  - [x] 2.2 Write the runtime stage
    - Base image: `eclipse-temurin:21-jre-alpine`
    - Declare `ARG JAR_FILE=todoapp/build/libs/todoapp-0.0.1-SNAPSHOT.jar`
    - `WORKDIR /app`
    - `COPY --from=builder /app/${JAR_FILE} app.jar`
    - `EXPOSE 8080`
    - `ENTRYPOINT ["java", "-jar", "app.jar"]`
    - _Requirements: 1.5, 1.6, 9.1_
  - [x] 2.3 Verify the image builds locally
    - From repo root: `docker build -f todoapp/Dockerfile.backend -t todoapp-backend:latest .`
    - Confirm the build succeeds and the final image contains only the JRE + JAR
    - _Requirements: 1.1–1.6, 9.1_

- [x] 3. Create `todoapp/frontend/nginx.conf`
  - Create the file with a single `server` block listening on port 80
  - Add a `location` block using regex `~ ^/(login|register|todo|subtask)` that `proxy_pass`es to `http://backend:8080`, forwarding `Host` and `X-Real-IP` headers
  - Add a catch-all `location /` block with `try_files $uri $uri/ /index.html` for Angular SPA routing
  - Set `root /usr/share/nginx/html` and `index index.html`
  - _Requirements: 3.1, 3.2, 3.3_

- [x] 4. Update `todoapp/frontend/src/environments/environment.ts` for Docker
  - Set `production: true`
  - Set `apiBaseUrl: ''` (empty string — same-origin; Nginx proxies to backend)
  - Leave the development override (`environment.development.ts`) pointing at `http://localhost:8080` so local dev is unaffected
  - _Requirements: 4.1, 4.2, 4.3_

- [x] 5. Create `todoapp/frontend/Dockerfile.frontend`
  - [x] 5.1 Write the Node builder stage
    - Base image: `node:20-alpine`, named `node-builder`
    - `WORKDIR /app`
    - `COPY package*.json ./`
    - `RUN npm ci` — installs deps before copying source (layer-cache optimization)
    - `COPY . .`
    - `RUN npm run build` — runs `ng build` in production mode; outputs to `dist/frontend/browser/`
    - _Requirements: 2.1, 2.2_
  - [x] 5.2 Write the Nginx serving stage
    - Base image: `nginx:1.27-alpine`
    - `COPY --from=node-builder /app/dist/frontend/browser/ /usr/share/nginx/html/`
    - `COPY nginx.conf /etc/nginx/conf.d/default.conf`
    - `EXPOSE 80`
    - _Requirements: 2.3, 2.4, 2.5, 9.2_
  - [x] 5.3 Verify the image builds locally
    - From `todoapp/frontend/`: `docker build -f Dockerfile.frontend -t todoapp-frontend:latest .`
    - Confirm the final image contains only Nginx + compiled assets — no Node, no TypeScript
    - _Requirements: 2.1–2.5, 9.2_

- [x] 6. Create `docker-compose.yml` at repo root
  - [x] 6.1 Define the `backend` service
    - `build.context: .` and `build.dockerfile: todoapp/Dockerfile.backend`
    - `ports: "8080:8080"`
    - `environment: SPRING_DATASOURCE_URL=jdbc:sqlite:/app/data/todo.db`
    - `volumes: todo-data:/app/data`
    - Connect to `todoapp-network`
    - _Requirements: 5.1, 5.3, 5.5, 5.6, 6.1_
  - [x] 6.2 Define the `frontend` service
    - `build.context: todoapp/frontend` and `build.dockerfile: Dockerfile.frontend`
    - `ports: "4200:80"`
    - `depends_on: backend`
    - Connect to `todoapp-network`
    - _Requirements: 5.1, 5.2, 5.4, 5.5, 10.1_
  - [x] 6.3 Define the named volume and bridge network
    - Declare `volumes: todo-data:` (named, managed by Docker)
    - Declare `networks: todoapp-network: driver: bridge`
    - _Requirements: 5.5, 6.1, 6.2_

- [ ] 7. Checkpoint — verify the full stack runs locally
  - Run `docker compose up --build` from the repo root
  - Confirm `http://localhost:4200` loads the Angular app in the browser
  - Confirm `http://localhost:8080` returns a response from Spring Boot
  - Confirm a `POST /login` through `localhost:4200` proxies correctly to the backend (check network tab or `curl -X POST http://localhost:4200/login`)
  - Run `docker compose down` and confirm data persists on `docker compose up` (no `-v`)
  - Ensure all tests pass, ask the user if questions arise.

- [x] 8. Create `Jenkinsfile` at repo root
  - [x] 8.1 Declare the pipeline skeleton
    - `pipeline { agent any }` with `stages { }` and `post { }` blocks
    - Use declarative syntax (not scripted)
    - _Requirements: 7.1_
  - [x] 8.2 Add the Checkout stage
    - `stage('Checkout') { steps { checkout scm } }`
    - _Requirements: 7.2_
  - [x] 8.3 Add the Backend Test stage
    - `dir('todoapp') { sh './gradlew test' }`
    - Archive JUnit results: `junit 'todoapp/build/test-results/**/*.xml'`
    - _Requirements: 7.3_
  - [x] 8.4 Add the Frontend Test stage
    - `dir('todoapp/frontend') { sh 'npm ci && npx vitest run' }`
    - _Requirements: 7.4_
  - [x] 8.5 Add the Build Backend Image stage
    - `sh "docker build -f todoapp/Dockerfile.backend -t todoapp-backend:${env.BUILD_NUMBER} ."`
    - Runs from workspace root
    - _Requirements: 7.5_
  - [x] 8.6 Add the Build Frontend Image stage
    - `sh "docker build -f todoapp/frontend/Dockerfile.frontend -t todoapp-frontend:${env.BUILD_NUMBER} todoapp/frontend/"`
    - _Requirements: 7.6_
  - [x] 8.7 Add the `post { always { } }` block
    - Archive JUnit XML: `junit allowEmptyResults: true, testResults: 'todoapp/build/test-results/**/*.xml'`
    - Optional workspace cleanup: `cleanWs()`
    - _Requirements: 7.3_

- [x] 9. Add `.dockerignore` files
  - [x] 9.1 Create `.dockerignore` at repo root (for the backend build context)
    - Exclude: `.git/`, `todoapp/frontend/`, `todoapp/build/`, `todoapp/.gradle/`, `todoapp/todo.db`, `todoapp/bin/`, `dockerfile` (old)
    - _Requirements: 9.1, 6.3_
  - [x] 9.2 Create `todoapp/frontend/.dockerignore` (for the frontend build context)
    - Exclude: `node_modules/`, `dist/`, `.angular/`, `*.spec.ts`, `.git/`
    - _Requirements: 9.2_

- [~] 10. Final checkpoint — smoke test the complete stack
  - Run `docker compose up --build` from repo root in Git Bash
  - `curl http://localhost:4200/` — expect 200 + HTML
  - `curl -X POST http://localhost:4200/login` — expect 4xx from the backend (not a 404 from Nginx), confirming the proxy route works
  - `curl http://localhost:4200/dashboard` — expect 200 + `index.html` (Angular SPA routing fallback)
  - Run `docker compose down` then `docker compose up` (no `--build`, no `-v`) and confirm previously created todos are still present
  - Ensure all tests pass, ask the user if questions arise.

---

## Notes

- Tasks marked with `*` are optional and can be skipped for a faster MVP — none in this plan since it's infrastructure, not logic
- The old `dockerfile` at the repo root is superseded by `todoapp/Dockerfile.backend`; it can be left in place or deleted
- Jenkins must run on a port other than 8080 to avoid conflicting with the Spring Boot container — use `--httpPort=9090`
- The `environment.development.ts` file is unaffected; it keeps `apiBaseUrl: 'http://localhost:8080'` for local `ng serve` use
- All shell commands use Bash syntax (Git Bash); `./gradlew` not `gradlew.bat`
- Property-based tests are not applicable here — this is infrastructure; correctness is validated through integration smoke tests in checkpoints 7 and 10

## Task Dependency Graph

```json
{
  "waves": [
    { "id": 0, "tasks": ["1"] },
    { "id": 1, "tasks": ["2.1", "3", "4"] },
    { "id": 2, "tasks": ["2.2", "5.1"] },
    { "id": 3, "tasks": ["2.3", "5.2"] },
    { "id": 4, "tasks": ["5.3", "6.1", "6.2", "6.3"] },
    { "id": 5, "tasks": ["8.1", "9.1", "9.2"] },
    { "id": 6, "tasks": ["8.2"] },
    { "id": 7, "tasks": ["8.3", "8.4"] },
    { "id": 8, "tasks": ["8.5"] },
    { "id": 9, "tasks": ["8.6", "8.7"] }
  ]
}
```

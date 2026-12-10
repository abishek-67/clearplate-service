# ClearPlate (`clearplate-service`) — Engineering & Agent Rules

This document defines the mandatory engineering standards and architectural constraints for **ClearPlate** (`clearplate-service`), a Java 21 + Spring Boot 3.4 Last-Hour Food Clearance microservice. Every milestone and pull request must adhere strictly to these rules.

---

## 1. Tech Stack

- **Language & Framework:** Java 21, Spring Boot 3.4.x, Maven
- **Primary Database & Migrations:** PostgreSQL 16, Flyway
- **Caching / Coordination:** Redis 7
- **Messaging / Event Streaming:** Apache Kafka (KRaft)
- **API & Observability:** Springdoc OpenAPI, Spring Boot Actuator
- **Testing:** JUnit 5, Testcontainers (PostgreSQL, Redis, Kafka)

---

## 2. Package Structure

Use **package-by-feature** under the base package `com.clearplate.clearance`:

```text
com.clearplate.clearance
├── auth      # Authentication, authorization, JWT/security configuration
├── store     # Store management and merchant onboarding
├── listing   # Last-hour clearance listings and inventory
├── order     # Reservation/order lifecycle and concurrency control
├── outbox    # Transactional outbox pattern and Kafka event publishing
└── common    # Shared exceptions, ProblemDetail error handling, config, utilities
```

---

## 3. Persistence & API Boundary Rules

- **Schema Management:** Never use `spring.jpa.hibernate.ddl-auto=update` or `create`. Always set `spring.jpa.hibernate.ddl-auto=validate` and manage all schema changes via versioned Flyway SQL migrations (`src/main/resources/db/migration`).
- **Open Session in View:** Always keep `spring.jpa.open-in-view=false` to prevent lazy-loading leaks and unexpected queries during view/JSON serialization.
- **DTO Isolation:** Never expose `@Entity` classes directly in controller signatures (request bodies or responses). Always use Java `record` DTOs paired with Jakarta Bean Validation (`@Valid`).

---

## 4. Error Handling

- Implement centralized exception handling using `@RestControllerAdvice`.
- Return **RFC 7807 `ProblemDetail`** responses (`application/problem+json`) with consistent, machine-readable application error codes (e.g., `errorCode` extension property) alongside HTTP status, title, and detail.

---

## 5. Testing Gate

- Never mark a milestone complete until `mvn test` passes cleanly with zero failures or skipped milestone tests.
- Integration and persistence tests must run against real infrastructure dependencies via **Testcontainers** (PostgreSQL, Redis, Kafka) where applicable—avoid substituting H2 for PostgreSQL behavior.

---

## 6. Scope Discipline

- Only implement the **current milestone** explicitly requested.
- Do not jump ahead to future milestones, add speculative abstractions, or introduce unrequested boilerplate.

---

## 7. Git & Branching Workflow

- **Branching:** Never commit directly to `main`. Before starting any new milestone, create a dedicated feature branch (e.g., `feat/milestone-2-schema-auth`).
- **Commit Format:** Use Conventional Commits (`feat:`, `fix:`, `test:`, `chore:`, `docs:`).
- **Clean Repo Hygiene:** Never commit secrets, `.env` files, or `target/` artifacts.
- **Milestone Sign-Off:** At the end of each milestone, after `mvn test` passes, show `git status` and suggest the exact commit message, then wait for user approval before committing or pushing.


# E-commerce API: Spring Boot + JWT

REST API for an e-commerce platform built with Java 21 and Spring Boot. It provides product catalog, cart, checkout, customer, and administration features, and is deployed on AWS.

**Live demo:** https://d23ev6ydugwou7.cloudfront.net/productos

**Frontend repo:** [ecommerce-web-jwt-angular](https://github.com/LNath4n/ecommerce-web-jwt-angular)

---

## Features

- **Authentication and email verification:** JWT-based authentication, registration, and verification emails backed by DynamoDB tokens.
- **Product catalog:** filtering, categories, platforms, popular-product lists, and admin product management.
- **Shopping and payments:** carts, PayPal checkout, order history, and PayPal webhooks.
- **Asynchronous order processing:** SQS handles order expiration/reconciliation and queued PayPal events; failed messages can be routed to a dead-letter queue.
- **Reviews:** product reviews, summaries, and purchase eligibility checks.
- **Digital products:** admin-managed virtual codes, encrypted in storage and hashed for lookup.
- **Image storage:** local files in development and S3 in production.
- **Resilience and observability:** rate limiting, Redis-backed caching, and health endpoints for liveness, readiness, and dependency status.
- **API documentation and tests:** Swagger/OpenAPI in development, JUnit/Mockito tests, and a Postman collection run with Newman in CI.

## Tech stack

| Area | Technologies |
|---|---|
| Backend | Java 21, Spring Boot, Spring Security, JWT, Spring Data JPA / Hibernate |
| Data and messaging | PostgreSQL, Redis, DynamoDB, Amazon SQS |
| Testing | JUnit, Mockito, Postman, Newman |
| Local development | Docker Compose, Floci (local AWS services), Mailpit |
| AWS | EC2, ECR, RDS, ElastiCache, S3, DynamoDB, SQS, IAM |
| CI/CD | GitHub Actions |

## Architecture

```text
Controller → Service → Repository → Entity
```

Controllers expose the REST API, services implement business logic, and repositories use Spring Data JPA. PayPal webhook events and order jobs are processed asynchronously by an SQS worker. In development, Floci supplies local DynamoDB and SQS endpoints; production uses AWS services.

The GitHub Actions workflow runs tests, builds and pushes the container image to ECR, then deploys it to EC2 through AWS Systems Manager.

## Local setup

### Prerequisites

- Java 21
- Docker Compose
- PostgreSQL (the provided `compose.yaml` does not start PostgreSQL)
- Maven is optional; the repository includes the Maven wrapper

### 1. Start local dependencies

```bash
docker compose up -d
```

This starts Redis, Floci (including its UI), and Mailpit. The development profile points DynamoDB and SQS to Floci and creates the local verification table and order queues.

### 2. Create the database

Create a PostgreSQL database named `ferreviky`, then set the database connection and required secrets as environment variables. For example, in PowerShell:

```powershell
$env:DB_SERVER = "localhost"
$env:DB_NAME = "ferreviky"
$env:DB_USERNAME = "your_username"
$env:DB_PASSWORD = "your_password"
$env:JWT_SECRET_KEY = "<base64-encoded-secret-at-least-32-bytes>"
$env:CODES_KEY = "<base64-encoded-32-byte-AES-key>"
$env:CODES_HMAC_KEY = "<base64-encoded-HMAC-key>"
```

Generate your own random keys and keep them out of source control. To test PayPal checkout locally, also set `CLIENT_ID`, `CLIENT_SECRET`, and `PAYPAL_WEBHOOK` to your PayPal sandbox credentials and webhook ID. The local profile sends email to Mailpit at http://localhost:8025.

### 3. Run the API

The `dev` profile is active by default.

```powershell
.\mvnw.cmd spring-boot:run
```

On macOS/Linux, use `./mvnw spring-boot:run`. The API listens at http://localhost:8080.

### 4. Explore and check the API

- Swagger UI: http://localhost:8080/swagger-ui.html
- OpenAPI document: http://localhost:8080/v3/api-docs
- Liveness probe: `GET /health/live`
- Readiness probe: `GET /health/ready`
- Full dependency status: `GET /health` (includes PostgreSQL, Redis, DynamoDB, and SQS)

Swagger/OpenAPI is enabled in development and disabled in the production profile. The Postman collection used by CI is at `Postman/Postman Coleccion.postman_collection.json`.

### Tests

Run the unit tests with:

```powershell
.\mvnw.cmd test
```

The GitHub Actions workflow also starts the local dependencies, launches the API, and runs the Postman collection with Newman.

## Author

**Nathan Vargas** — Backend-focused Full Stack Developer (Java · Spring Boot · AWS)

[GitHub](https://github.com/LNath4n) · [LinkedIn](https://www.linkedin.com/in/nathanvargas)

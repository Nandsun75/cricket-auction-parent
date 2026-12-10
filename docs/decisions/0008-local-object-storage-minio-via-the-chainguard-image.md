# ADR-0008: Local object storage: MinIO via the Chainguard image

- Status: Accepted
- Date: 2026-12-10
- Deciders: user (product owner), lead/architect

## Context
MinIO stopped publishing images on Docker Hub (`minio/minio` no longer exists) and quay.io needs a login.

## Decision
docker-compose uses `chainguard/minio:latest` (the MinIO server built from source by Chainguard). The app talks S3 API through a `BlobStorage` interface (FEAT-004), so S3/Azure Blob can replace it.

## Consequences
Only the `latest` tag is free on Chainguard; pin a digest if reproducibility matters. If this image disappears, swap in another S3-compatible server (SeaweedFS, RustFS) with no code change.

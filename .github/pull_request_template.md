## Summary

<!-- Briefly describe what changed and why -->

## Release & Architecture Checklist

- [ ] PR title follows Conventional Commits (`feat: ...`, `fix: ...`, `refactor: ...`, `chore: ...`) — *required when targeting `main`*
- [ ] Target branch is `main` *(or `release` **only** for a scheduled `main` → `release` cut or urgent `hotfix/*`)*
- [ ] `mvn clean verify` (ArchUnit + Testcontainers + JaCoCo report) passes locally
- [ ] Any new tenant table is registered in `TenantPredicateInspector`
- [ ] Any Flyway migration (`V{N}__*.sql`) is **backward-compatible** (additive Expand-Contract) so rolling back the backend JAR or running alongside `ims-portal` is safe
- [ ] If REST DTOs changed, exported OpenAPI spec (`openapi-tenant.json`) / `ims-portal` types are coordinated

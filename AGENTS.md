# Repository rules for contributors and agents

- **Database comments**: any database, table, or column created by project code or migrations must have a comment. PostgreSQL uses `COMMENT ON DATABASE`, `COMMENT ON TABLE`, and `COMMENT ON COLUMN`. See `docs/development/database-standards.md`.
- **No legacy branding**: do not introduce legacy project names, logos, customer data, configs, or identifiers into pages, code, docs, resources, or tests.
- **Development environment**: run builds/tests through the isolated Docker Compose project in `compose.dev.yml` (containers `commonbase-dev-maven`, `commonbase-dev-node`, `commonbase-dev-postgres`).
- **Module boundaries**: business modules depend on scheduler APIs, not on Quartz; v1 avoids Redis for core startup and session state.
- **Release alignment**: production must run the tested image built from the GitHub tag/commit; do not build different code on the production host.
- **Git**: do not push commits to remotes unless the maintainer explicitly asks for it.

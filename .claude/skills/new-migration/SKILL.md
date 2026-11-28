---
name: new-migration
description: Scaffold the next Flyway migration (V{n+1}__<snake_name>.sql) in backend/src/main/resources/db/migration with the project's conventions. Never edits existing migrations.
disable-model-invocation: true
argument-hint: <short description, e.g. chore photo attachments>
---

# New Flyway migration

Migrations live in `backend/src/main/resources/db/migration/` and are **forward-only**. Never edit,
rename or delete an existing migration: one on `origin/main` may already be applied in production
(a hook blocks it). Fix mistakes with a new migration.

## Steps

1. **Find the highest version numerically.** A plain `ls` sorts as text (`V9` after `V30`), so:

   ```bash
   ls backend/src/main/resources/db/migration | sed -nE 's/^V([0-9]+)__.*/\1/p' | sort -n | tail -1
   ```

   Also check `git ls-tree --name-only origin/main backend/src/main/resources/db/migration/` and
   other open branches you know of: if another branch already took `n+1`, coordinate before merging.

2. **Name it** `V{n+1}__<snake_name>.sql` from `$ARGUMENTS` (lowercase, underscores, short and
   specific, e.g. `V31__chore_photo_attachments.sql`). Create only this new file.

3. **Write it following the existing conventions** (see V29, V30):
   - **Header comment** naming the epic/feature (e.g. `-- E12: ...`) and what changes and why.
   - **Comments explaining why**, not what: limits, cascade choices, legacy columns, backfills.
   - **Foreign keys** inline with an explicit `ON DELETE` (`CASCADE` for owned rows, `SET NULL`
     when history should survive an account deletion).
   - **Indexes** for every foreign key and lookup not covered by a primary key or unique
     constraint, named `ix_<table>_<cols>`.
   - **CHECK constraints** for enums, ranges and lengths (`char_length(btrim(x)) BETWEEN 1 AND 80`),
     named `ck_<table>_<what>` / `<table>_<col>_check`; unique constraints `uq_<table>_<cols>`.
   - `UUID PRIMARY KEY DEFAULT gen_random_uuid()`, `TIMESTAMPTZ NOT NULL DEFAULT NOW()` for
     `created_at` / `updated_at`.
   - Adding a `NOT NULL` column to an existing table: give a default, backfill, then change the
     default if new rows should differ (V30 step 3).
   - When widening a constraint whose name varies between databases, find it by definition
     (`pg_constraint`) rather than by name (V30 step 1).
   - `COMMENT ON COLUMN` for columns that become legacy.

4. **Remind the user**: a migration makes a backend rollback unsafe (the old image can't undo it),
   so ship fixes forward. Update the JPA entities to match, then run the backend tests through the
   `backend-test` skill.

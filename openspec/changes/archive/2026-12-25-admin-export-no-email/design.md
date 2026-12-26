## Context

`account-data-export` delivers an export through the `data_export_ready` notification and Pengaturan. Its Resend step looks up `users.email`, finds nothing, and logs a skip.

## Goals / Non-Goals

**Goals:** the panel says what happened to an export.

**Non-Goals:** sending the email, storing an address, or removing the worker's email step.

## Decisions

### D1: Fixed texts, not a per-row delivery status

The panel could show per row whether an email was sent. That needs a stored delivery result, so a migration, for a value that is always "no" today. When addresses are stored, the change that adds them decides what the cell shows.

## Risks / Trade-offs

- [Someone adds an address later and forgets these texts] → The spec sentence ties them to `account-data-export`: "while the server stores no email address for a user".

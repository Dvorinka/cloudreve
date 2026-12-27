-- Resume validation fields for interrupted multipart uploads:
-- local_mtime: local source file mtime in unix milliseconds at session creation
-- previous_version: optimistic-concurrency entity precondition captured with the session
ALTER TABLE upload_sessions ADD COLUMN local_mtime BIGINT;
ALTER TABLE upload_sessions ADD COLUMN previous_version TEXT NOT NULL DEFAULT '';

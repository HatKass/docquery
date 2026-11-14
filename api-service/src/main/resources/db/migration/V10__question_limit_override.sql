-- Phase 9: per-user daily question limit, set by a platform admin on the Admin page.
-- NULL: the configured default (QUOTA_DAILY_QUESTIONS_PER_USER) applies; 0 means "no limit".
ALTER TABLE app_user ADD COLUMN question_limit_override integer CHECK (question_limit_override >= 0);

-- The daily spending cap sums today's ledger rows on every question.
-- (chat_usage_created_idx and embedding_usage_created_idx from V8 already cover "created_at >= today".)

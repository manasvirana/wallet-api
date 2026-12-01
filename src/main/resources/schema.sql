CREATE TABLE IF NOT EXISTS accounts (
    id TEXT NOT NULL PRIMARY KEY,
    balance_paise INTEGER NOT NULL DEFAULT 0 CHECK (balance_paise >= 0)
) STRICT;

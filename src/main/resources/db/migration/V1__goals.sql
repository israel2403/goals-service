CREATE TABLE user_profile (
    id uuid PRIMARY KEY,
    roles text[] NOT NULL,
    status text NOT NULL,
    time_zone text NOT NULL,
    created_at timestamptz NOT NULL
);
CREATE TABLE daily_counts (
    user_id uuid NOT NULL,
    local_date date NOT NULL,
    words bigint NOT NULL CHECK (words >= 0),
    phrases bigint NOT NULL CHECK (phrases >= 0),
    PRIMARY KEY (user_id, local_date)
);
CREATE TABLE daily_validations (
    specialist_id uuid NOT NULL,
    local_date date NOT NULL,
    words bigint NOT NULL CHECK (words >= 0),
    phrases bigint NOT NULL CHECK (phrases >= 0),
    PRIMARY KEY (specialist_id, local_date)
);
CREATE TABLE unsent (
    contribution_id uuid PRIMARY KEY,
    contributor_id uuid,
    saved_at timestamptz,
    submitted_at timestamptz,
    deleted_at timestamptz
);
CREATE INDEX unsent_activity ON unsent (contributor_id, saved_at);
CREATE TABLE pending_review (
    contribution_id uuid PRIMARY KEY,
    kind text CHECK (kind IN ('WORD', 'PHRASE')),
    submitted_at timestamptz,
    closed_at timestamptz
);
CREATE INDEX review_queue ON pending_review (submitted_at) WHERE closed_at IS NULL;
CREATE TABLE take_verdicts (
    contribution_id uuid NOT NULL,
    number integer NOT NULL CHECK (number BETWEEN 1 AND 3),
    specialist_id uuid NOT NULL,
    decided_at timestamptz NOT NULL,
    arrival bigint GENERATED ALWAYS AS IDENTITY,
    PRIMARY KEY (contribution_id, number)
);
CREATE TABLE contribution_credit (
    contribution_id uuid NOT NULL,
    type text NOT NULL CHECK (type IN ('recorded', 'validated')),
    user_id uuid NOT NULL,
    local_date date NOT NULL,
    kind text NOT NULL CHECK (kind IN ('WORD', 'PHRASE')),
    PRIMARY KEY (contribution_id, type)
);
CREATE TABLE pending_corrections (
    contribution_id uuid NOT NULL,
    user_id uuid NOT NULL,
    number integer NOT NULL,
    requested_at timestamptz NOT NULL,
    expression text,
    PRIMARY KEY (contribution_id, number)
);
CREATE INDEX pending_corrections_user ON pending_corrections (user_id, requested_at);
CREATE TABLE processed_events (event_id uuid PRIMARY KEY);
CREATE TABLE goal_settings (
    singleton boolean PRIMARY KEY CHECK (singleton),
    words integer NOT NULL CHECK (words > 0),
    phrases integer NOT NULL CHECK (phrases > 0),
    evening time NOT NULL,
    unsent_hours integer NOT NULL CHECK (unsent_hours > 0),
    pending_hours integer NOT NULL CHECK (pending_hours > 0),
    escalation_hours integer NOT NULL CHECK (escalation_hours > pending_hours),
    inactive_days integer NOT NULL CHECK (inactive_days > 0),
    quiet_start time NOT NULL,
    quiet_end time NOT NULL
);
INSERT INTO goal_settings VALUES (true, 5, 3, '18:00', 24, 24, 48, 3, '21:00', '08:00');
CREATE TABLE sent_reminders (dedup_key text PRIMARY KEY);
CREATE TABLE outbox (
    seq bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id uuid NOT NULL UNIQUE,
    user_id uuid NOT NULL,
    data jsonb NOT NULL,
    created_at timestamptz NOT NULL,
    published_at timestamptz
);
CREATE INDEX outbox_unpublished ON outbox (seq) WHERE published_at IS NULL;

-- =====================================================================
-- PingPong: local SQLite schema, version 1
-- One database file per logged-in account. Wipe it on logout.
--
-- Conventions
--   * Timestamps are INTEGER epoch milliseconds.
--   * Ids that come from the server (user_id, conversation_id, device_id,
--     conversation_seq) are stored as-is and are never generated locally.
--   * "extra" columns hold JSON text for fields that have no column yet.
--     Never query inside them, because the JSON1 functions are not guaranteed on Android.
--   * Extensible enums (kind, send_state, transfer_state...) have NO CHECK
--     constraint on purpose, because SQLite cannot alter a CHECK later.
--   * Enable foreign keys on every connection: PRAGMA foreign_keys = ON;
--   * Written for the SQLite on Android 8 (API 26): no STRICT tables,
--     no generated columns, no UPSERT/RETURNING, no DROP/RENAME COLUMN.
-- =====================================================================

-- ---------------------------------------------------------------------
-- ACCOUNT (exactly one row: who owns this database)
-- ---------------------------------------------------------------------
CREATE TABLE account (
    id         INTEGER PRIMARY KEY CHECK (id = 1),
    user_id    INTEGER NOT NULL,
    device_id  INTEGER NOT NULL,
    created_at INTEGER NOT NULL
);

-- ---------------------------------------------------------------------
-- PEOPLE
-- ---------------------------------------------------------------------
-- Every user we have ever seen (search result, chat partner, group member, ourselves).
-- username/name are nullable because a group member can arrive as a bare id.
CREATE TABLE users (
    user_id      INTEGER PRIMARY KEY,
    username     TEXT,
    name         TEXT,
    bio          TEXT,
    profile_pic  TEXT,                          -- file name served from /dps
    is_blocked   INTEGER NOT NULL DEFAULT 0 CHECK (is_blocked IN (0, 1)),  -- blocked by me
    last_seen_at INTEGER,                       -- cached presence, NULL = hidden/unknown
    updated_at   INTEGER NOT NULL
);
CREATE UNIQUE INDEX users_username_uq ON users (username);   -- NULLs are allowed many times

-- Cached devices + libsodium public keys. The sender needs one row per recipient device
-- (and per own other device) to encrypt message:send.
CREATE TABLE user_devices (
    device_id   INTEGER PRIMARY KEY,
    user_id     INTEGER NOT NULL,
    public_key  TEXT    NOT NULL,
    device_name TEXT,
    platform    TEXT,
    is_revoked  INTEGER NOT NULL DEFAULT 0 CHECK (is_revoked IN (0, 1)),
    fetched_at  INTEGER NOT NULL
);
CREATE INDEX user_devices_user_idx ON user_devices (user_id);

-- ---------------------------------------------------------------------
-- CONVERSATIONS
-- ---------------------------------------------------------------------
CREATE TABLE conversations (
    conversation_id    INTEGER PRIMARY KEY,                 -- server id
    type               TEXT    NOT NULL CHECK (type IN ('direct', 'group')),
    peer_user_id       INTEGER,                             -- direct only: the other person
    name               TEXT,                                -- group only
    picture_url        TEXT,                                -- group only
    created_by         INTEGER,
    created_at         INTEGER,
    last_seq           INTEGER NOT NULL DEFAULT 0 CHECK (last_seq >= 0),
                       -- highest conversation_seq received or confirmed by the server.
                       -- Sent as last_message_seq_num in conversation:openOrExit.
    last_read_seq      INTEGER NOT NULL DEFAULT 0 CHECK (last_read_seq >= 0),
                       -- how far I have read (drives the unread badge)
    last_seen_sent_seq INTEGER NOT NULL DEFAULT 0 CHECK (last_seen_sent_seq >= 0),
                       -- last value the server acked for message:seen.
                       -- If last_read_seq > this, re-send message:seen after reconnect.
    muted_until        INTEGER,                             -- NULL = not muted
    is_pinned          INTEGER NOT NULL DEFAULT 0 CHECK (is_pinned IN (0, 1)),
    pinned_at          INTEGER,
    is_archived        INTEGER NOT NULL DEFAULT 0 CHECK (is_archived IN (0, 1)),
    left_at            INTEGER,                             -- I left / was removed (group)
    draft              TEXT,
    extra              TEXT
);
CREATE UNIQUE INDEX conversations_peer_uq ON conversations (peer_user_id)
    WHERE type = 'direct' AND peer_user_id IS NOT NULL;      -- one direct chat per person

-- Members + the receipts of every member.
-- last_delivered_seq / last_seen_seq map 1:1 to the server's conversation_members columns
-- and to the "message:receipts_status", "message:delivered" and "message:seen" events.
CREATE TABLE conversation_members (
    conversation_id inTEGER NOT NULL REFERENCES conversations (conversation_id) ON DELETE CASCADE,
    user_id         INTEGER NOT NULL,                       -- soft reference to users (may not be loaded yet)
    role            TEXT    NOT NULL DEFAULT 'member',      -- 'admin' | 'member'
    joined_at       INTEGER,
    left_at         INTEGER,
    last_delivered_seq INTEGER NOT NULL DEFAULT 0 CHECK (last_delivered_seq >= 0),
    last_seen_seq      INTEGER NOT NULL DEFAULT 0 CHECK (last_seen_seq >= 0),
    PRIMARY KEY (conversation_id, user_id)
);
CREATE INDEX conversation_members_user_idx ON conversation_members (user_id);

-- ---------------------------------------------------------------------
-- MESSAGES
-- One row per visible message. Reactions, edits and delete-for-everyone are not rows:
-- they arrive as message:send events too, but are applied onto the target message
-- (see message_reactions and the edited_at / deleted_at columns).
-- ---------------------------------------------------------------------
CREATE TABLE messages (
    message_id        INTEGER PRIMARY KEY AUTOINCREMENT,    -- local id, used by the UI and child tables
    event_id          TEXT    NOT NULL,                     -- UUID created by the sender; the stable cross-device id
    conversation_id   INTEGER NOT NULL REFERENCES conversations (conversation_id) ON DELETE CASCADE,
    conversation_seq  INTEGER CHECK (conversation_seq IS NULL OR conversation_seq > 0),
                      -- NULL only for my own message not yet confirmed by the server
    sender_id         INTEGER NOT NULL,
    sender_device_id  INTEGER,                              -- NULL for imported history
    is_outgoing       INTEGER NOT NULL DEFAULT 0 CHECK (is_outgoing IN (0, 1)),
                      -- 1 when sent by me (this device or another device of mine)
    kind              TEXT    NOT NULL DEFAULT 'text',
                      -- 'text' now; later 'image','video','audio','voice','file','location','contact','system'
    body              TEXT,                                 -- text, or the caption of a media message
    reply_to_event_id TEXT,                                 -- event_id of the replied message (may not be loaded yet)
    is_forwarded      INTEGER NOT NULL DEFAULT 0 CHECK (is_forwarded IN (0, 1)),
    send_state        TEXT    NOT NULL DEFAULT 'sent',
                      -- outgoing: 'queued' (not sent yet) -> 'sent' (server gave a seq) | 'failed'.
                      -- incoming: always 'sent'. Retry = re-encrypt the plaintext for the current devices.
    sent_at           INTEGER,                              -- sender's clock (from inside the encrypted payload)
    received_at       INTEGER NOT NULL,                     -- local clock when stored
    edited_at         INTEGER,
    edit_seq          INTEGER,                              -- seq of the edit event, so an older edit never wins
    deleted_at        INTEGER,                              -- "delete for everyone" tombstone (clear body, keep row)
    deleted_by        INTEGER,
    hidden_at         INTEGER,                              -- "delete for me"
    extra             TEXT,
    UNIQUE (conversation_id, sender_id, event_id)           -- makes server re-deliveries harmless
);
-- A seq is unique inside a conversation (NULLs excluded). Also serves unread counts and gap checks.
CREATE UNIQUE INDEX messages_conv_seq_uq ON messages (conversation_id, conversation_seq)
    WHERE conversation_seq IS NOT NULL;
-- Chat screen order: confirmed messages by seq, unconfirmed ones at the bottom.
-- Queries must use exactly this ORDER BY expression to use the index.
CREATE INDEX messages_timeline_idx ON messages
    (conversation_id, COALESCE(conversation_seq, 9223372036854775807), message_id);
-- Find the target of a reply / reaction / edit / delete.
CREATE INDEX messages_event_idx ON messages (conversation_id, event_id);
-- Outbox scan on app start / reconnect.
CREATE INDEX messages_unsent_idx ON messages (send_state, message_id) WHERE send_state <> 'sent';

CREATE TABLE message_reactions (
    message_id   INTEGER NOT NULL REFERENCES messages (message_id) ON DELETE CASCADE,
    reactor_id   INTEGER NOT NULL,
    emoji        TEXT    NOT NULL,
    reaction_seq INTEGER,                                   -- ignore events with a lower seq than the stored one
    reacted_at   INTEGER NOT NULL,
    PRIMARY KEY (message_id, reactor_id)                    -- one reaction per person per message
);

-- ---------------------------------------------------------------------
-- OUTBOX FOR NON-MESSAGE EVENTS (reaction, edit, delete-for-everyone, ...)
-- Text/media messages are queued in messages.send_state. Everything else that must be sent
-- through message:send but is not a message is queued here as plaintext JSON,
-- encrypted per recipient device at send time, deleted after the server accepts it.
-- ---------------------------------------------------------------------
CREATE TABLE outgoing_events (
    event_id        TEXT    PRIMARY KEY,
    conversation_id INTEGER NOT NULL REFERENCES conversations (conversation_id) ON DELETE CASCADE,
    kind            TEXT    NOT NULL,                       -- 'reaction' | 'edit' | 'delete_for_everyone' | ...
    target_event_id TEXT,
    payload         TEXT    NOT NULL,                       -- plaintext JSON
    attempts        INTEGER NOT NULL DEFAULT 0,
    last_error      TEXT,
    created_at      INTEGER NOT NULL
);
CREATE INDEX outgoing_events_created_idx ON outgoing_events (created_at);

-- ---------------------------------------------------------------------
-- FUTURE: MEDIA (empty until you build media sending)
-- A media message is a normal messages row (kind = 'image' ...) plus 1..n rows here.
-- ---------------------------------------------------------------------
CREATE TABLE attachments (
    attachment_id  INTEGER PRIMARY KEY AUTOINCREMENT,
    message_id     INTEGER NOT NULL REFERENCES messages (message_id) ON DELETE CASCADE,
    position       INTEGER NOT NULL DEFAULT 0,              -- order inside an album
    media_type     TEXT    NOT NULL,                        -- 'image' | 'video' | 'audio' | 'voice' | 'file'
    mime_type      TEXT,
    file_name      TEXT,
    size_bytes     INTEGER,
    width          INTEGER,
    height         INTEGER,
    duration_ms    INTEGER,
    waveform       BLOB,                                    -- voice messages
    thumb_blob     BLOB,                                    -- tiny preview shown before download
    remote_id      TEXT,                                    -- id/url of the encrypted blob on the server
    enc_key        BLOB,                                    -- per-file key (travels inside the encrypted message)
    enc_header     BLOB,                                    -- libsodium stream header / nonce
    sha256         TEXT,
    local_path     TEXT,                                    -- decrypted file in app storage
    transfer_state TEXT    NOT NULL DEFAULT 'pending',      -- pending | uploading | uploaded | downloading | downloaded | failed
    extra          TEXT,
    UNIQUE (message_id, position)
);

-- ---------------------------------------------------------------------
-- FUTURE: CALL HISTORY (empty until you build calls; feeds the Calls tab)
-- ---------------------------------------------------------------------
CREATE TABLE call_logs (
    call_id         TEXT    PRIMARY KEY,                    -- server id
    conversation_id INTEGER NOT NULL REFERENCES conversations (conversation_id) ON DELETE CASCADE,
    initiator_id    INTEGER,
    call_type       TEXT    NOT NULL,                       -- 'voice' | 'video'
    direction       TEXT    NOT NULL,                       -- 'incoming' | 'outgoing'
    status          TEXT    NOT NULL,                       -- ringing | accepted | rejected | missed | ended | failed
    started_at      INTEGER NOT NULL,
    answered_at     INTEGER,
    ended_at        INTEGER,
    extra           TEXT
);
CREATE INDEX call_logs_started_idx ON call_logs (started_at DESC);
CREATE INDEX call_logs_conversation_idx ON call_logs (conversation_id, started_at DESC);

-- ---------------------------------------------------------------------
-- MISC KEY/VALUE (history-transfer done flag, last sync times, ...)
-- ---------------------------------------------------------------------
CREATE TABLE kv (
    key   TEXT PRIMARY KEY,
    value TEXT
);

-- ---------------------------------------------------------------------
-- VIEWS (derived data, nothing is stored twice)
-- ---------------------------------------------------------------------

-- Tick status of my messages, computed from the members' receipt watermarks.
-- status: failed | sending | sent (one tick) | delivered | seen.
-- In a group, delivered/seen means ALL active other members; per-person detail is in conversation_members.
CREATE VIEW v_message_status AS
SELECT
    m.message_id,
    m.conversation_id,
    m.conversation_seq,
    CASE
        WHEN m.send_state = 'failed'        THEN 'failed'
        WHEN m.conversation_seq IS NULL     THEN 'sending'
        WHEN m.conversation_seq <= IFNULL((
                SELECT MIN(cm.last_seen_seq) FROM conversation_members cm
                 WHERE cm.conversation_id = m.conversation_id
                   AND cm.left_at IS NULL AND cm.user_id <> m.sender_id), 0) THEN 'seen'
        WHEN m.conversation_seq <= IFNULL((
                SELECT MIN(cm.last_delivered_seq) FROM conversation_members cm
                 WHERE cm.conversation_id = m.conversation_id
                   AND cm.left_at IS NULL AND cm.user_id <> m.sender_id), 0) THEN 'delivered'
        ELSE 'sent'
    END AS status
FROM messages m
WHERE m.is_outgoing = 1;

-- Chat list: conversation + last message + unread count. Sort in the query:
--   ORDER BY is_pinned DESC, last_activity_at DESC
CREATE VIEW v_chat_list AS
SELECT
    c.*,
    lm.message_id   AS last_message_id,
    lm.kind         AS last_message_kind,
    lm.body         AS last_message_body,
    lm.sender_id    AS last_message_sender_id,
    lm.is_outgoing  AS last_message_is_outgoing,
    lm.deleted_at   AS last_message_deleted_at,
    COALESCE(lm.sent_at, lm.received_at, c.created_at, 0) AS last_activity_at,
    (SELECT COUNT(*) FROM messages u
      WHERE u.conversation_id = c.conversation_id
        AND u.is_outgoing = 0
        AND u.conversation_seq > c.last_read_seq
        AND u.hidden_at IS NULL
        AND u.deleted_at IS NULL) AS unread_count
FROM conversations c
LEFT JOIN messages lm ON lm.message_id = (
    SELECT m.message_id FROM messages m
     WHERE m.conversation_id = c.conversation_id AND m.hidden_at IS NULL
     ORDER BY COALESCE(m.sent_at, m.received_at) DESC, COALESCE(m.conversation_seq, 0) DESC, m.message_id DESC
     LIMIT 1);

-- ---------------------------------------------------------------------
-- OPTIONAL: search chat (feature 19). FTS4 because FTS5 is not guaranteed on Android.
-- Delete this whole block if you don't want search yet. You can add it later
-- in a 002 file, but existing rows then need a one-time:
--   INSERT INTO messages_fts(messages_fts) VALUES('rebuild');
-- ---------------------------------------------------------------------
CREATE VIRTUAL TABLE messages_fts USING fts4(content="messages", body);

CREATE TRIGGER messages_fts_bu BEFORE UPDATE OF body ON messages BEGIN
    DELETE FROM messages_fts WHERE docid = OLD.message_id;
END;
CREATE TRIGGER messages_fts_bd BEFORE DELETE ON messages BEGIN
    DELETE FROM messages_fts WHERE docid = OLD.message_id;
END;
CREATE TRIGGER messages_fts_au AFTER UPDATE OF body ON messages BEGIN
    INSERT INTO messages_fts(docid, body) VALUES (NEW.message_id, NEW.body);
END;
CREATE TRIGGER messages_fts_ai AFTER INSERT ON messages BEGIN
    INSERT INTO messages_fts(docid, body) VALUES (NEW.message_id, NEW.body);
END;

PRAGMA user_version = 2;
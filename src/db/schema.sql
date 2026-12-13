CREATE TABLE IF NOT EXISTS users (
  id UUID PRIMARY KEY,
  phone TEXT NOT NULL UNIQUE,
  username TEXT NOT NULL UNIQUE,
  display_name TEXT NOT NULL,
  avatar_url TEXT,
  about TEXT NOT NULL DEFAULT 'Hey there! I am using Patra.',
  password_hash TEXT NOT NULL,
  fcm_token TEXT,
  last_seen_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS conversations (
  id UUID PRIMARY KEY,
  user_a_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  user_b_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  hidden_a BOOLEAN NOT NULL DEFAULT FALSE,
  hidden_b BOOLEAN NOT NULL DEFAULT FALSE,
  cleared_a_at TIMESTAMPTZ,
  cleared_b_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  UNIQUE (user_a_id, user_b_id)
);

ALTER TABLE conversations
  ADD COLUMN IF NOT EXISTS hidden_a BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE conversations
  ADD COLUMN IF NOT EXISTS hidden_b BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE conversations
  ADD COLUMN IF NOT EXISTS cleared_a_at TIMESTAMPTZ;
ALTER TABLE conversations
  ADD COLUMN IF NOT EXISTS cleared_b_at TIMESTAMPTZ;

CREATE TABLE IF NOT EXISTS messages (
  id UUID PRIMARY KEY,
  conversation_id UUID NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
  sender_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  client_msg_id TEXT,
  type TEXT NOT NULL DEFAULT 'text',
  body TEXT,
  media_url TEXT,
  media_mime TEXT,
  media_size INTEGER,
  status TEXT NOT NULL DEFAULT 'sent',
  reply_to_id UUID REFERENCES messages(id) ON DELETE SET NULL,
  delivered_at TIMESTAMPTZ,
  read_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  UNIQUE (sender_id, client_msg_id)
);

ALTER TABLE messages
  ADD COLUMN IF NOT EXISTS reply_to_id UUID REFERENCES messages(id) ON DELETE SET NULL;

CREATE INDEX IF NOT EXISTS idx_conversations_user_a
  ON conversations (user_a_id, updated_at DESC);

CREATE INDEX IF NOT EXISTS idx_conversations_user_b
  ON conversations (user_b_id, updated_at DESC);

CREATE INDEX IF NOT EXISTS idx_messages_conv_created
  ON messages (conversation_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_messages_conv_status
  ON messages (conversation_id, status);

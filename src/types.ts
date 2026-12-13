export type MessageType = 'text' | 'image' | 'video' | 'audio' | 'file';
export type MessageStatus = 'sent' | 'delivered' | 'read';

export interface UserRow {
  id: string;
  phone: string;
  username: string;
  display_name: string;
  avatar_url: string | null;
  about: string;
  password_hash: string;
  fcm_token: string | null;
  last_seen_at: Date | string;
  created_at: Date | string;
}

export interface UserPublic {
  id: string;
  phone: string;
  username: string;
  displayName: string;
  avatarUrl: string | null;
  about: string;
  lastSeenAt: string;
  isOnline?: boolean;
}

export interface ConversationRow {
  id: string;
  user_a_id: string;
  user_b_id: string;
  hidden_a?: boolean;
  hidden_b?: boolean;
  cleared_a_at?: Date | string | null;
  cleared_b_at?: Date | string | null;
  created_at: Date | string;
  updated_at: Date | string;
}

export interface MessageRow {
  id: string;
  conversation_id: string;
  sender_id: string;
  client_msg_id: string | null;
  type: MessageType;
  body: string | null;
  media_url: string | null;
  media_mime: string | null;
  media_size: number | null;
  status: MessageStatus;
  reply_to_id?: string | null;
  delivered_at: Date | string | null;
  read_at: Date | string | null;
  created_at: Date | string;
}

export interface ReplyPreview {
  id: string;
  senderId: string;
  senderName: string;
  type: MessageType;
  body: string | null;
}

export interface MessagePublic {
  id: string;
  conversationId: string;
  senderId: string;
  clientMsgId: string | null;
  type: MessageType;
  body: string | null;
  mediaUrl: string | null;
  mediaMime: string | null;
  mediaSize: number | null;
  status: MessageStatus;
  replyToId: string | null;
  replyTo: ReplyPreview | null;
  deliveredAt: string | null;
  readAt: string | null;
  createdAt: string;
}

function toIso(value: Date | string | null): string | null {
  if (!value) return null;
  return value instanceof Date ? value.toISOString() : new Date(value).toISOString();
}

export function toPublicUser(row: UserRow, isOnline?: boolean): UserPublic {
  return {
    id: row.id,
    phone: row.phone,
    username: row.username,
    displayName: row.display_name,
    avatarUrl: row.avatar_url,
    about: row.about,
    lastSeenAt: toIso(row.last_seen_at) ?? new Date().toISOString(),
    ...(typeof isOnline === 'boolean' ? { isOnline } : {}),
  };
}

export function toPublicMessage(
  row: MessageRow,
  replyTo: ReplyPreview | null = null
): MessagePublic {
  return {
    id: row.id,
    conversationId: row.conversation_id,
    senderId: row.sender_id,
    clientMsgId: row.client_msg_id,
    type: row.type,
    body: row.body,
    mediaUrl: row.media_url,
    mediaMime: row.media_mime,
    mediaSize: row.media_size,
    status: row.status,
    replyToId: row.reply_to_id ?? null,
    replyTo,
    deliveredAt: toIso(row.delivered_at),
    readAt: toIso(row.read_at),
    createdAt: toIso(row.created_at) ?? new Date().toISOString(),
  };
}

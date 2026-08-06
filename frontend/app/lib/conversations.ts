import { ChatMessage, SavedConversation } from "@/app/types";

const STORAGE_KEY = "quanta.chat.conversations";
const MAX_SAVED_CONVERSATIONS = 20;

function isBrowser(): boolean {
  return typeof window !== "undefined";
}

function readAll(): SavedConversation[] {
  if (!isBrowser()) return [];
  try {
    const raw = window.localStorage.getItem(STORAGE_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed : [];
  } catch (error) {
    console.error("Failed to read saved conversations:", error);
    return [];
  }
}

function writeAll(conversations: SavedConversation[]): void {
  if (!isBrowser()) return;
  window.localStorage.setItem(STORAGE_KEY, JSON.stringify(conversations));
}

export function generateConversationId(): string {
  return `conv_${Date.now()}_${Math.random().toString(36).slice(2, 10)}`;
}

function deriveTitle(messages: ChatMessage[]): string {
  const firstUserMessage = messages.find((message) => message.role === "user");
  if (!firstUserMessage) return "New conversation";
  const trimmed = firstUserMessage.content.trim();
  return trimmed.length > 60 ? `${trimmed.slice(0, 60)}...` : trimmed || "New conversation";
}

/**
 * Persists (creates or updates) a conversation. Conversations are capped to the most recently
 * updated `MAX_SAVED_CONVERSATIONS` entries to keep localStorage usage bounded.
 */
export function saveConversation(id: string, messages: ChatMessage[]): void {
  if (messages.length === 0) return;

  const conversations = readAll();
  const existingIndex = conversations.findIndex((conversation) => conversation.id === id);
  const updated: SavedConversation = {
    id,
    title: deriveTitle(messages),
    messages,
    updatedAt: Date.now(),
  };

  if (existingIndex >= 0) {
    conversations[existingIndex] = updated;
  } else {
    conversations.push(updated);
  }

  const trimmed = conversations
    .sort((a, b) => b.updatedAt - a.updatedAt)
    .slice(0, MAX_SAVED_CONVERSATIONS);

  writeAll(trimmed);
}

export function listConversations(): SavedConversation[] {
  return readAll().sort((a, b) => b.updatedAt - a.updatedAt);
}

export function loadConversation(id: string): SavedConversation | null {
  return readAll().find((conversation) => conversation.id === id) ?? null;
}

export function deleteConversation(id: string): void {
  const conversations = readAll().filter((conversation) => conversation.id !== id);
  writeAll(conversations);
}

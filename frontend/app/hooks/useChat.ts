"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { ChatMessage } from "@/app/types";
import { streamChatMessage } from "@/app/lib/api";
import { generateConversationId, loadConversation, saveConversation } from "@/app/lib/conversations";

interface UseChatReturn {
  messages: ChatMessage[];
  input: string;
  setInput: (value: string) => void;
  loading: boolean;
  error: string | null;
  conversationId: string;
  handleSend: () => Promise<void>;
  handleClearError: () => void;
  startNewConversation: () => void;
  openConversation: (id: string) => void;
}

export function useChat(): UseChatReturn {
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [input, setInput] = useState("");
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [conversationId, setConversationId] = useState<string>(() => generateConversationId());
  const latestRequestIdRef = useRef(0);

  // Autosave the conversation to local storage whenever the message list changes.
  useEffect(() => {
    if (messages.length === 0) return;
    saveConversation(conversationId, messages);
  }, [messages]);

  const handleSend = useCallback(async () => {
    const trimmed = input.trim();
    if (!trimmed || loading) return;

    const userMessage: ChatMessage = { role: "user", content: trimmed };
    const updatedMessages = [...messages, userMessage];

    setMessages(updatedMessages);
    setInput("");
    setLoading(true);
    setError(null);

    const requestId = ++latestRequestIdRef.current;
    let assistantIndex = -1;

    try {
      setMessages((prev) => {
        assistantIndex = prev.length;
        return [...prev, { role: "assistant", content: "" }];
      });

      const sources = await streamChatMessage(updatedMessages, (chunk) => {
        if (requestId !== latestRequestIdRef.current) return;

        setMessages((prev) => {
          const next = [...prev];
          const current = next[assistantIndex];
          if (current) {
            next[assistantIndex] = { ...current, content: current.content + chunk };
          }
          return next;
        });
      });

      if (requestId !== latestRequestIdRef.current) return;

      setMessages((prev) => {
        const next = [...prev];
        const current = next[assistantIndex];
        if (current) {
          next[assistantIndex] = { ...current, sources };
        }
        return next;
      });

      setLoading(false);
    } catch (err) {
      if (requestId !== latestRequestIdRef.current) return;

      console.error("Chat error:", err);
      setError("Could not get a response right now. Please try again.");
    }
  }, [input, loading, messages]);

  const handleClearError = useCallback(() => setError(null), []);

  const startNewConversation = useCallback(() => {
    setConversationId(generateConversationId());
    setMessages([]);
    setInput("");
    setError(null);
  }, []);

  const openConversation = useCallback((id: string) => {
    const conversation = loadConversation(id);
    if (!conversation) return;

    setConversationId(conversation.id);
    setMessages(conversation.messages);
    setInput("");
    setError(null);
  }, []);

  return {
    messages,
    input,
    setInput,
    loading,
    error,
    conversationId,
    handleSend,
    handleClearError,
    startNewConversation,
    openConversation,
  };
}

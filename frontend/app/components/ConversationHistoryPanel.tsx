"use client";

import { useState } from "react";
import { SavedConversation } from "@/app/types";

interface ConversationHistoryPanelProps {
  conversations: SavedConversation[];
  activeConversationId: string | null;
  onSelect: (id: string) => void;
  onDelete: (id: string) => void;
  onClose: () => void;
}

export default function ConversationHistoryPanel({
  conversations,
  activeConversationId,
  onSelect,
  onDelete,
  onClose,
}: ConversationHistoryPanelProps) {
  const [filter, setFilter] = useState("");

  const filteredConversations = conversations.filter((conversation) =>
    conversation.title.toLowerCase().includes(filter.trim().toLowerCase())
  );

  const handleDelete = (index: number) => {
    const target = conversations[index];
    if (target) {
      onDelete(target.id);
    }
  };

  return (
    <div className="absolute right-0 top-full mt-2 w-80 max-h-[70vh] overflow-y-auto rounded-xl border border-white/10 bg-[#0f0f16] shadow-2xl z-20">
      <div className="p-3 border-b border-white/10 flex items-center justify-between gap-2">
        <input
          value={filter}
          onChange={(e) => setFilter(e.target.value)}
          placeholder="Filter conversations..."
          className="flex-1 bg-white/[0.04] border border-white/[0.08] rounded-lg px-2.5 py-1.5 text-xs text-white outline-none focus:border-cyan-500/50"
        />
        <button
          onClick={onClose}
          className="text-xs text-gray-500 hover:text-gray-300 transition-colors"
        >
          Close
        </button>
      </div>

      {filteredConversations.length === 0 ? (
        <p className="text-xs text-gray-500 px-3 py-4 text-center">No saved conversations yet.</p>
      ) : (
        <ul className="divide-y divide-white/5">
          {filteredConversations.map((conversation, index) => (
            <li
              key={conversation.id}
              className={`flex items-center justify-between gap-2 px-3 py-2.5 hover:bg-white/[0.03] cursor-pointer ${
                conversation.id === activeConversationId ? "bg-cyan-500/10" : ""
              }`}
              onClick={() => onSelect(conversation.id)}
            >
              <div className="min-w-0">
                <p className="text-xs text-gray-200 truncate">{conversation.title}</p>
                <p className="text-[10px] text-gray-600">
                  {new Date(conversation.updatedAt).toLocaleString()}
                </p>
              </div>
              <button
                onClick={(e) => {
                  e.stopPropagation();
                  handleDelete(index);
                }}
                className="text-[10px] text-rose-400/70 hover:text-rose-400 transition-colors flex-shrink-0"
              >
                Delete
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

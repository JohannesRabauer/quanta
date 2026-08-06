"use client";

import { useState } from "react";
import { ChatSource } from "@/app/types";

interface SourceCitationsProps {
  sources: ChatSource[];
}

export default function SourceCitations({ sources }: SourceCitationsProps) {
  const [expandedPath, setExpandedPath] = useState<string | null>(null);

  if (sources.length === 0) return null;

  return (
    <div className="mt-3 pt-3 border-t border-white/10">
      <p className="text-xs text-gray-500 mb-2 font-medium uppercase tracking-wide">Sources</p>
      <ul className="space-y-1">
        {sources.map((source) => {
          const isExpanded = expandedPath === source.path;
          return (
            <li key={source.path} className="flex flex-col gap-1">
              <button
                type="button"
                onClick={() => setExpandedPath(isExpanded ? null : source.path)}
                className="flex items-start gap-2 text-left w-full group"
              >
                <svg
                  className="w-3.5 h-3.5 text-cyan-500/70 mt-0.5 flex-shrink-0"
                  fill="none"
                  stroke="currentColor"
                  viewBox="0 0 24 24"
                >
                  <path
                    strokeLinecap="round"
                    strokeLinejoin="round"
                    strokeWidth={2}
                    d="M9 12h6m-6 4h6m2 5H7a2 2 0 01-2-2V5a2 2 0 012-2h5.586a1 1 0 01.707.293l5.414 5.414a1 1 0 01.293.707V19a2 2 0 01-2 2z"
                  />
                </svg>
                <div className="min-w-0 flex-1">
                  <p className="text-xs text-cyan-300/80 font-medium truncate group-hover:text-cyan-300">
                    {source.name}
                  </p>
                  <p className="text-xs text-gray-600 truncate">{source.path}</p>
                </div>
                {source.snippet && (
                  <span className="text-[10px] text-gray-600 flex-shrink-0">
                    {isExpanded ? "Hide" : "Show"}
                  </span>
                )}
              </button>
              {isExpanded && source.snippet && (
                <p className="ml-5 text-xs text-gray-400 whitespace-pre-wrap border-l border-white/10 pl-2">
                  {source.snippet}
                </p>
              )}
            </li>
          );
        })}
      </ul>
    </div>
  );
}

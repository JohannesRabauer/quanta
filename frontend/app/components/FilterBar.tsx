"use client";

import { SearchFiltersState } from "@/app/types";

interface FilterBarProps {
  filters: SearchFiltersState;
  onChange: (filters: SearchFiltersState) => void;
  onApply: () => void;
  disabled?: boolean;
}

const inputClasses =
  "px-3 py-2 text-xs rounded-lg bg-white/[0.04] text-white border border-white/[0.08] focus:border-cyan-500/50 focus:bg-white/[0.06] outline-none placeholder-gray-500 transition-all duration-200";

export default function FilterBar({
  filters,
  onChange,
  onApply,
  disabled,
}: FilterBarProps) {
  const hasActiveFilters =
    filters.extension.trim() !== "" ||
    filters.modifiedAfter !== "" ||
    filters.modifiedBefore !== "";

  const handleClear = () => {
    onChange({ extension: "", modifiedAfter: "", modifiedBefore: "" });
    onApply();
  };

  return (
    <div className="flex flex-wrap items-center gap-2 mt-3">
      <input
        type="text"
        value={filters.extension}
        onChange={(e) => onChange({ ...filters, extension: e.target.value })}
        placeholder="File type (e.g. pdf)"
        aria-label="Filter by file extension"
        className={`${inputClasses} w-40`}
      />
      <div className="flex items-center gap-1.5 text-[11px] text-gray-500">
        <span>Modified</span>
        <input
          type="date"
          value={filters.modifiedAfter}
          onChange={(e) => onChange({ ...filters, modifiedAfter: e.target.value })}
          aria-label="Modified after"
          className={inputClasses}
        />
        <span>to</span>
        <input
          type="date"
          value={filters.modifiedBefore}
          onChange={(e) => onChange({ ...filters, modifiedBefore: e.target.value })}
          aria-label="Modified before"
          className={inputClasses}
        />
      </div>
      <button
        type="button"
        onClick={onApply}
        disabled={disabled}
        className="px-3 py-2 text-xs rounded-lg bg-cyan-600/80 hover:bg-cyan-500/80 disabled:bg-gray-700 disabled:cursor-not-allowed text-white transition-colors"
      >
        Apply filters
      </button>
      {hasActiveFilters && (
        <button
          type="button"
          onClick={handleClear}
          className="px-3 py-2 text-xs rounded-lg text-gray-400 hover:text-cyan-400 transition-colors"
        >
          Clear
        </button>
      )}
    </div>
  );
}

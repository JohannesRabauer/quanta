export interface FileMetadata {
  name: string;
  path: string;
  lastModified?: number | null;
  summary?: string | null;
  tags?: string | null;
  relations?: string | null;
}

/**
 * User-facing search filter state. Date fields are kept as `yyyy-mm-dd` strings so they
 * bind directly to `<input type="date">` and are converted to epoch millis at request time.
 */
export interface SearchFiltersState {
  extension: string;
  modifiedAfter: string;
  modifiedBefore: string;
}

export const EMPTY_SEARCH_FILTERS: SearchFiltersState = {
  extension: "",
  modifiedAfter: "",
  modifiedBefore: "",
};

export interface ChatSource {
  name: string;
  path: string;
}

export interface ChatMessage {
  role: "user" | "assistant";
  content: string;
  sources?: ChatSource[];
}

export interface ChatApiResponse {
  answer: string;
  sources: ChatSource[];
}

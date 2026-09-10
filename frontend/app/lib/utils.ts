/**
 * Splits a comma-separated string into a trimmed, non-empty array of strings.
 */
export function parseList(value: string | null | undefined): string[] {
  if (!value) return [];
  return value
    .split(",")
    .map((item) => item.trim())
    .filter((item) => item.length > 0);
}

/**
 * Normalizes a comma-separated string into a stable, de-duplicated list representation.
 */
export function normalizeListInput(value: string): string {
  return Array.from(new Set(parseList(value))).join(", ");
}

/**
 * Converts a `yyyy-mm-dd` date input value into epoch millis.
 * When `endOfDay` is true, the time is set to the last millisecond of that day,
 * so date-range filters can use it as an inclusive upper bound.
 */
export function dateInputToEpochMillis(
  value: string,
  endOfDay = false
): number | undefined {
  if (!value) return undefined;
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return undefined;
  if (endOfDay) {
    date.setHours(23, 59, 59, 999);
  } else {
    date.setHours(0, 0, 0, 0);
  }
  return date.getTime();
}

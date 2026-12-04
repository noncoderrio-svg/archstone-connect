// Release E: CSV files for download. UTF-8 with a real byte-order mark (so Excel reads Hindi and Marathi), every cell
// quoted, quotes doubled, and a cell that a spreadsheet could run as a formula is made plain text with a leading '.
// (crm.ts keeps its own older lead export as it is.)

/** Starts a formula in Excel, Google Sheets or LibreOffice. */
const FORMULA_START = /^[=+\-@\t\r]/;

export function csvCell(value: unknown): string {
  let text = value === null || value === undefined ? '' : typeof value === 'object' ? JSON.stringify(value) : String(value);
  if (FORMULA_START.test(text)) text = `'${text}`;
  return `"${text.replace(/"/g, '""')}"`;
}

/** A whole CSV file: the BOM, a header row, then one row per item, lines ended with CRLF. */
export function toCsv(columns: string[], rows: Record<string, unknown>[]): string {
  const lines = [columns.map(csvCell).join(','), ...rows.map((r) => columns.map((c) => csvCell(r[c])).join(','))];
  return `\uFEFF${lines.join('\r\n')}\r\n`;
}

/** Today's India date, for file names. */
export const istDate = (now = Date.now()) => new Date(now + 330 * 60000).toISOString().slice(0, 10);

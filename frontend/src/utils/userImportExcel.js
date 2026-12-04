// Excel template and parser for the bulk "Upload Excel" tab of the add-user dialog.
//
// exceljs is loaded on demand: it is only needed by someone downloading the template or choosing a
// file, and it is too big to put in front of every page load.
import { ROLES, roleLabel } from '../auth/roles.js';

/** Most users one upload may create. The server enforces the same cap (UserService.MAX_BULK_ROWS). */
export const MAX_BULK_USERS = 50;

const HEADERS = ['Name', 'Email', 'Role'];
const XLSX_TYPE = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet';

const loadExcel = async () => (await import('exceljs')).default;

/**
 * Builds and downloads users-template.xlsx: Name, Email, Role, with the Role cells limited to a
 * dropdown of `allowedRoles` (shown by their labels). Anything typed that isn't on the list is
 * refused by the spreadsheet itself, before the file ever gets here.
 *
 * The list is written inline rather than pointing at a range on another sheet: well under Excel's
 * 255-character limit for every role set, and it survives the trip through Numbers and Google
 * Sheets, which handle cross-sheet list sources less reliably.
 */
export async function downloadUserTemplate(allowedRoles) {
  const ExcelJS = await loadExcel();
  const wb = new ExcelJS.Workbook();
  const ws = wb.addWorksheet('Users', { views: [{ state: 'frozen', ySplit: 1 }] });

  ws.columns = [
    { header: HEADERS[0], key: 'name', width: 30 },
    { header: HEADERS[1], key: 'email', width: 36 },
    { header: HEADERS[2], key: 'role', width: 26 },
  ];
  ws.getRow(1).font = { bold: true };

  const list = `"${allowedRoles.map(roleLabel).join(',')}"`;
  for (let r = 2; r <= MAX_BULK_USERS + 1; r++) {
    ws.getCell(`C${r}`).dataValidation = {
      type: 'list',
      allowBlank: true,
      formulae: [list],
      showErrorMessage: true,
      errorStyle: 'stop',
      errorTitle: 'Pick a role',
      error: 'Choose a role from the dropdown list.',
      showInputMessage: true,
      promptTitle: 'Role',
      prompt: 'Pick from the list.',
    };
  }

  const buffer = await wb.xlsx.writeBuffer();
  const url = URL.createObjectURL(new Blob([buffer], { type: XLSX_TYPE }));
  const a = document.createElement('a');
  a.href = url;
  a.download = 'users-template.xlsx';
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
}

const norm = (s) => String(s ?? '').trim().toLowerCase().replace(/[\s_-]+/g, ' ');

/** Label or enum name → enum, e.g. "Branch Admin" / "admin" → ADMIN. Null when it is neither. */
const ROLE_BY_TEXT = new Map(ROLES.flatMap((r) => [[norm(r), r], [norm(roleLabel(r)), r]]));
export const roleFromText = (text) => ROLE_BY_TEXT.get(norm(text)) ?? null;

const HEADER_KEYS = {
  name: 'fullName', 'full name': 'fullName', fullname: 'fullName',
  email: 'email', 'email address': 'email',
  role: 'role',
};

/**
 * Reads the first sheet of an .xlsx into `[{ fullName, email, roleText, role }]`. `role` is the
 * enum (or null when the text matches no role); `roleText` is what the cell said, for display.
 *
 * Columns are found by header text, in any order. The header is the first non-empty row; fully
 * blank rows after it are skipped. Cells are read through `.text`, which flattens what Excel
 * stores as rich text, hyperlinks (it turns typed emails into links) and formula results.
 *
 * Throws an Error with a user-facing message when the file can't be read or lacks a column.
 */
export async function parseUserWorkbook(file) {
  const ExcelJS = await loadExcel();
  const wb = new ExcelJS.Workbook();
  try {
    await wb.xlsx.load(await file.arrayBuffer());
  } catch {
    throw new Error('Could not read this file. Save it as an Excel workbook (.xlsx) and try again.');
  }
  const ws = wb.worksheets[0];
  if (!ws) throw new Error('The workbook has no sheets.');

  const cellText = (row, col) => String(row.getCell(col).text ?? '').trim();
  const isBlank = (row) => {
    for (let c = 1; c <= Math.max(row.cellCount, 3); c++) if (cellText(row, c)) return false;
    return true;
  };

  let headerRow = null;
  const columns = {};
  const rows = [];
  ws.eachRow({ includeEmpty: false }, (row) => {
    if (isBlank(row)) return;
    if (!headerRow) {
      headerRow = row.number;
      for (let c = 1; c <= row.cellCount; c++) {
        const key = HEADER_KEYS[norm(cellText(row, c))];
        if (key && columns[key] == null) columns[key] = c;
      }
      return;
    }
    const roleText = columns.role ? cellText(row, columns.role) : '';
    rows.push({
      fullName: columns.fullName ? cellText(row, columns.fullName) : '',
      email: columns.email ? cellText(row, columns.email) : '',
      roleText,
      role: roleFromText(roleText),
    });
  });

  const missing = ['fullName', 'email', 'role'].filter((k) => columns[k] == null);
  if (headerRow && missing.length > 0) {
    const names = { fullName: 'Name', email: 'Email', role: 'Role' };
    throw new Error(`The sheet is missing the ${missing.map((k) => names[k]).join(', ')} column. `
      + 'Start from the template so the columns are Name, Email and Role.');
  }
  return rows;
}

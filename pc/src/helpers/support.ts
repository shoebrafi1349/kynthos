/**
 * Where a donation goes (round 135). The page opens from Settings only; nothing in the app asks for money.
 * The UPI link carries no amount: people type it in their UPI app, which also shows who they are paying.
 */
export const UPI_ID = "rafi.2000@yescred";
export const UPI_LINK = `upi://pay?pa=${UPI_ID}&pn=Rafi&cu=INR`;
export const GITHUB_LINK = "https://github.com/sponsors/shoebrafi1349";

/** UPI_LINK as a QR code, one string per row. Make a new one when the link changes. */
export const UPI_CODE = [
  "111111100111101100011001001111111",
  "100000101001110111010001101000001",
  "101110100101000000001010001011101",
  "101110100111110101010100101011101",
  "101110101110000000000010001011101",
  "100000100101111001000001001000001",
  "111111101010101010101010101111111",
  "000000000000010011001100100000000",
  "101010100111111110010101000010010",
  "011011011100100010000000011001001",
  "010110100111110011001100011010101",
  "010110011100100000010001011100011",
  "101001110111100000000000111000010",
  "100110010111010101010101111100101",
  "001010111011100000100010001111111",
  "111110010000100101010111000110000",
  "000101100110001001000101111101111",
  "001010001101110011100100101001111",
  "000111101110001000101010101101111",
  "000101010101100001100111001011010",
  "101011110000010010101010111001001",
  "000111001110001110111111101001001",
  "100011100101000110111100000000011",
  "011101011111101011101101100000000",
  "101010100100101111010101111110010",
  "000000001010001010000000100011101",
  "111111100111110001001101101010011",
  "100000100001010000001000100011011",
  "101110101011101000010000111110011",
  "101110100110111101010000110111011",
  "101110101111001000000011010011101",
  "100000100111110101110110100010010",
  "111111101110111001001110111100011",
];

/** Light modules around the code, which cameras need to find it. */
export const CODE_EDGE = 4;

/** The dark squares as one SVG path. */
export function codePath(rows: readonly string[], edge = CODE_EDGE): string {
  let path = "";
  rows.forEach((row, y) => {
    for (const run of row.matchAll(/1+/g)) path += `M${run.index + edge} ${y + edge}h${run[0].length}v1h-${run[0].length}z`;
  });
  return path;
}

/** Whether UPI comes first. It only changes the order: both ways are always shown. */
export function inIndia(language: string, timeZone: string): boolean {
  return /-IN$/i.test(language) || timeZone === "Asia/Kolkata" || timeZone === "Asia/Calcutta";
}

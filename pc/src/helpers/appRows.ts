type Row = { desktop?: unknown; game_key?: string | null; name?: string; uuid: string };

/** The host will not rename or remove this entry. */
const BUILT_IN = "Desktop";

/**
 * The host entries the "Desktop and apps" tab shows: everything that is not a library game.
 * The desktop is always listed, also when the library shows it, so it can be edited. The host's built-in "Desktop"
 * does the same as "Windows Desktop", so it only shows when it is the only one.
 */
export function appRowsWithoutGames<T extends Row>(rows: T[], gameUuids: Set<string>): T[] {
  const hasOwn = rows.some((r) => r.desktop && r.name !== BUILT_IN);
  return rows.filter((r) => !(hasOwn && r.desktop && r.name === BUILT_IN) && (Boolean(r.desktop) || (!r.game_key && !gameUuids.has(r.uuid))));
}

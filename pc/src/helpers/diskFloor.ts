// Pure logic of Settings > Downloads > "Keep free space on the drive": the stepper and its words.
// No Solid and no Tauri here, so it is unit tested with `node --test` (diskFloor.test.mjs).

export const MIN_FLOOR_GB = 10;
export const MAX_FLOOR_GB = 500;
export const FLOOR_STEP_GB = 5;

/** The nearest step of 5 between 10 and 500 (a saved value outside the range is pulled in). */
export function clampFloorGb(gb: number): number {
  if (!Number.isFinite(gb)) return MIN_FLOOR_GB;
  const stepped = Math.round(gb / FLOOR_STEP_GB) * FLOOR_STEP_GB;
  return Math.min(MAX_FLOOR_GB, Math.max(MIN_FLOOR_GB, stepped));
}

/** One press of minus (-1) or plus (+1). */
export function stepFloorGb(gb: number, direction: 1 | -1): number {
  return clampFloorGb(clampFloorGb(gb) + direction * FLOOR_STEP_GB);
}

export function canStepFloor(gb: number, direction: 1 | -1): boolean {
  return stepFloorGb(gb, direction) !== clampFloorGb(gb);
}

const BYTES_PER_GB = 1024 * 1024 * 1024;

/** The total size of the smallest drive, or null when the PC reported none. */
export function smallestDriveBytes(drives: { total_bytes: number }[] | null | undefined): number | null {
  const sizes = (drives ?? []).map((d) => d.total_bytes).filter((n) => Number.isFinite(n) && n > 0);
  return sizes.length ? Math.min(...sizes) : null;
}

/** True when the saved floor is larger than the smallest drive (the PC then caps it at 80 percent of a drive). */
export function floorExceedsSmallestDrive(gb: number, drives: { total_bytes: number }[] | null | undefined): boolean {
  const smallest = smallestDriveBytes(drives);
  return smallest !== null && gb * BYTES_PER_GB > smallest;
}

/** "50 GB", with " (automatic)" while no value is saved. */
export function floorLabel(gb: number, isSet: boolean): string {
  return `${clampFloorGb(gb)} GB${isSet ? "" : " (automatic)"}`;
}

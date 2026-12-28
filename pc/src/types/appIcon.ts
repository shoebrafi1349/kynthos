import { isThemeKey } from "./theme";

/** The four drawings of the app icon, the same as in the phone app. */
export const iconDesigns = [
  { id: "pad", name: "The controller" },
  { id: "blocks", name: "Half game" },
  { id: "valley", name: "Mountain and valley" },
  { id: "world", name: "Block mountain" },
] as const;

export type IconDesign = (typeof iconDesigns)[number]["id"];

export const isIconDesign = (id: string): id is IconDesign => iconDesigns.some((d) => d.id === id);

const iconUrls = import.meta.glob("../assets/themes/kynthos-*.png", { eager: true, import: "default" }) as Record<string, string>;

/** The name the picture and the Rust side know an icon by: "mint" for the controller, "mint-valley" for the others. */
export function iconName(design: string, colour: string): string {
  const base = isThemeKey(colour) ? colour : "ice"; // colours of your own keep the Gold and ice icon
  return design === "pad" || !isIconDesign(design) ? base : `${base}-${design}`;
}

export const iconUrl = (name: string): string => iconUrls[`../assets/themes/kynthos-${name}.png`];

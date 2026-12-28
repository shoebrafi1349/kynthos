import { appDataDir, join, basename, dirname } from "@tauri-apps/api/path";
import { open } from "@tauri-apps/plugin-dialog";
import { copyFile, mkdir } from "@tauri-apps/plugin-fs";
import { iconName, isIconDesign, type IconDesign } from "../../types/appIcon";
import { CUSTOM_THEME, DEFAULT_THEME, isThemeKey, ownPair, pairVars } from "../../types/theme";
import { convertFileSrc } from "@tauri-apps/api/core";
import { load } from "@tauri-apps/plugin-store";
import { createSignal } from "solid-js";
import { commands } from "../../bindings";

const THEME_KEY = "theme";
const DAY_KEY = "theme_own_day";
const NIGHT_KEY = "theme_own_night";
const DESIGN_KEY = "icon_design";
const ICON_COLOUR_KEY = "icon_colour";
const LOOK_KEY = "look";
const FALLBACK = DEFAULT_THEME;

/** The colours in use, for anything that draws them itself. */
const [currentTheme, setCurrentTheme] = createSignal<string>(localStorage.getItem(THEME_KEY) || FALLBACK);
const storedDesign = localStorage.getItem(DESIGN_KEY) ?? "";
const [iconDesign, setIconDesign] = createSignal<IconDesign>(isIconDesign(storedDesign) ? storedDesign : "pad");
/** The icon's own colours; empty while it follows the app's. */
const [iconColour, setIconColour] = createSignal<string>(localStorage.getItem(ICON_COLOUR_KEY) ?? "");
/** The icon of the title bar, window and tray. */
const currentIcon = () => iconName(iconDesign(), iconColour() || currentTheme());
export { currentIcon, currentTheme, iconColour, iconDesign };

/** The variables two colours of your own set. */
export const customThemeVars = (day: string, night: string): Record<string, string> => pairVars(ownPair(day, night));

function clearCustomVars() {
  for (const k of Object.keys(customThemeVars("#000000", "#000000"))) {
    document.documentElement.style.removeProperty(k);
  }
}

export class ThemeManagerApi {
  /** Puts the chosen icon on the window and tray. */
  private async followIcon() {
    try {
      const r = await commands.kynthosSetThemeIcon(currentIcon());
      if (r.status === "error") console.warn("Theme icon:", r.error);
    } catch (e) {
      console.warn("Theme icon:", e);
    }
  }

  /** Picks the drawing of the app icon, and its colours ("" follows the app's). */
  public async chooseIcon(design: IconDesign, colour: string): Promise<void> {
    localStorage.setItem(DESIGN_KEY, design);
    localStorage.setItem(ICON_COLOUR_KEY, colour);
    setIconDesign(design);
    setIconColour(colour);
    await this.followIcon();
  }

  /** Applies one of the eight pairs or your own ("custom"). */
  public async applyTheme(key: string): Promise<void> {
    clearCustomVars();
    document.getElementById("theme-style")?.remove();
    try {
      if (key === CUSTOM_THEME) {
        const own = this.ownColours();
        document.documentElement.setAttribute("data-theme", FALLBACK);
        for (const [k, v] of Object.entries(customThemeVars(own.day, own.night))) {
          document.documentElement.style.setProperty(k, v);
        }
      } else {
        document.documentElement.setAttribute("data-theme", isThemeKey(key) ? key : FALLBACK);
      }
      localStorage.setItem(THEME_KEY, key);
      setCurrentTheme(key);
      await this.followIcon();
    } catch (e) {
      console.error("Failed to apply theme:", e);
      await this.revertToDefault();
    }
  }

  public async setOwnColours(day: string, night: string): Promise<void> {
    localStorage.setItem(DAY_KEY, day);
    localStorage.setItem(NIGHT_KEY, night);
    await this.applyTheme(CUSTOM_THEME);
  }

  public ownColours(): { day: string; night: string } {
    return { day: localStorage.getItem(DAY_KEY) || "#FFA94D", night: localStorage.getItem(NIGHT_KEY) || localStorage.getItem("theme_custom_accent") || "#4DABF7" };
  }

  public async revertToDefault(): Promise<void> {
    clearCustomVars();
    document.documentElement.setAttribute("data-theme", FALLBACK);
    localStorage.setItem(THEME_KEY, FALLBACK);
    setCurrentTheme(FALLBACK);
    await this.followIcon();
  }

  public async applyStoredTheme(): Promise<void> {
    let saved = localStorage.getItem(THEME_KEY) || FALLBACK;
    // The first start with the colour pairs: red was only the old default, so it becomes the new one.
    if (!localStorage.getItem(LOOK_KEY)) {
      localStorage.setItem(LOOK_KEY, "pairs");
      if (saved === "crimson") saved = FALLBACK;
    }
    // Older names (E1 to E8) are gone: those start on the default.
    await this.applyTheme(isThemeKey(saved) || saved === CUSTOM_THEME ? saved : FALLBACK);
  }

  public async addBackgroundImage(imagePath: string, blurAmount: number): Promise<void> {
    const bgEl = document.querySelector(".background-style") as HTMLElement | null;
    const blurEl = document.querySelector(".background-blur-whole") as HTMLElement | null;
    if (!imagePath || !bgEl || !blurEl) return;
    const imageName = await basename(imagePath);
    const targetPath = await join(await appDataDir(), "backgroundImages", imageName);
    await mkdir(await dirname(targetPath), { recursive: true });
    await copyFile(imagePath, targetPath);
    const store = await load("background_store.json", { autoSave: false, defaults: {} });
    await store.set("background_image", targetPath);
    await store.set("blur_amount", blurAmount);
    const link = await store.get<string>("background_image");
    if (link) {
      bgEl.style.backgroundImage = `url(${convertFileSrc(link)})`;
      blurEl.style.backdropFilter = `blur(${blurAmount}px)`;
    }
  }

  public async chooseAndSetBackgroundImage(blurAmount: number): Promise<void> {
    const imagePath = await open({ filters: [{ extensions: ["png", "jpeg", "jpg", "webp"], name: "Image" }], multiple: false });
    if (typeof imagePath === "string") await this.addBackgroundImage(imagePath, blurAmount);
  }

  public async removeBackground(): Promise<void> {
    const store = await load("background_store.json", { autoSave: false, defaults: {} });
    await store.set("background_image", "");
    await store.set("blur_amount", 0);
    window.location.reload();
  }

  public async loadBackgroundState(): Promise<{ applied: boolean; blur: number }> {
    const store = await load("background_store.json", { autoSave: false, defaults: {} });
    const path = await store.get<string>("background_image");
    const blur = await store.get<number>("blur_amount");
    return { applied: !!path, blur: blur ?? 5 };
  }
}

export const Themes = new ThemeManagerApi();

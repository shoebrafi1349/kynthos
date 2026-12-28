/* @refresh reload */
import { render } from "solid-js/web";
import "./styles.css";
import App from "./App";
import { DEFAULT_THEME, isThemeKey } from "./types/theme";

// One of the eight colours (or "custom"); App applies the full theme once it loads.
const stored = localStorage.getItem("theme") || DEFAULT_THEME;
const savedTheme = isThemeKey(stored) ? stored : DEFAULT_THEME;

// Apply the saved theme to the document element
document.documentElement.setAttribute("data-theme", savedTheme);

render(() => <App />, document.getElementById("root"));
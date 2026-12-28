/** The one place in the app that names the project Kynthos was made from (GPL-3.0 asks for it). */
export function Licences() {
  return (
    <details class="d-tiny">
      <summary style={{ cursor: "pointer" }}>Licences and credits</summary>
      <div style={{ "margin-top": "6px", "line-height": "1.6" }}>
        <p>
          Kynthos is a changed version of Fit-Launcher by CarrotRub. It is free software under the GNU General Public
          License, version 3, and comes with no warranty.
        </p>
        <p style={{ "margin-top": "6px" }}>
          It also includes Tauri, SolidJS, Tailwind CSS, Lucide icons, SQLite, LibreHardwareMonitor and the Lexend,
          Mulish, Bai Jamjuree and JetBrains Mono fonts, each under its own licence.
        </p>
      </div>
    </details>
  );
}

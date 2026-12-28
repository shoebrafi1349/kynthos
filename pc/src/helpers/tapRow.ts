/** Props that make a clickable row a real button: Tab reaches it, Enter and Space press it. */
export function tapRow(press: () => void) {
  return {
    onClick: press,
    onKeyDown: (e: KeyboardEvent) => {
      // Keys meant for a button or field inside the row stay there.
      if (e.target !== e.currentTarget || (e.key !== "Enter" && e.key !== " ")) return;
      e.preventDefault();
      press();
    },
    role: "button" as const,
    tabindex: 0,
  };
}

/** Preserve focus and support service dashboards served over plain HTTP. */
export async function copyText(value: string, container: HTMLElement) {
  try {
    await navigator.clipboard.writeText(value);
    return;
  } catch {
    if (!container.isConnected) throw new Error("Clipboard unavailable");
  }
  const field = document.createElement("textarea");
  const focused = document.activeElement as HTMLElement | null;
  field.value = value;
  field.readOnly = true;
  field.style.cssText = "position:fixed;left:-10000px;top:0";
  container.appendChild(field);
  try {
    field.focus();
    field.select();
    if (!document.execCommand("copy")) throw new Error("Clipboard unavailable");
  } finally {
    field.remove();
    focused?.focus({ preventScroll: true });
  }
}

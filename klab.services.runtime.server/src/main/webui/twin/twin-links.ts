/** Use one path segment even for federated IDs containing a slash. */
export function twinWebKey(id: string) {
  if (/^[A-Za-z0-9._-]+$/.test(id) && id !== "." && id !== "..") return id;
  const encoded = btoa(Array.from(new TextEncoder().encode(id), byte => String.fromCharCode(byte)).join(""));
  return `~${encoded.replaceAll("+", "-").replaceAll("/", "_").replace(/=+$/, "")}`;
}

export function twinPagePath(key: string) {
  return `dt/${key}`;
}

export function isTwinPublicationKey(key: string) {
  return /^published-[a-f0-9]{32}$/.test(key);
}

export interface AuthorityTerm { alias?: string | null; label?: string | null }
export type AuthorityTerms = ReadonlyMap<string, AuthorityTerm>;

// Match a complete k.IM terminal. Quoted values and the contents of bracketed codes are opaque.
// The two allowed escapes in a bracketed code are the same ones as AuthorityIdentitySyntax.encode.
const qualified = /"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|(?<![\w.:/-])([a-zA-Z][\w.-]*):(\[(?:\\[\]\\]|[^\]\\])*\]|[a-zA-Z0-9_]+)(?![\w.-])/g;
const authority = /^[A-Z][A-Z0-9_]+(?:\.[A-Z][A-Z0-9_]+)*$/;
const simpleCode = /^(?:[a-z][a-z0-9_]*|[A-Z][A-Z0-9_]+|[0-9]+)$/;

function decodedCode(part: string): string {
  return part.startsWith("[") ? part.slice(1, -1).replace(/\\([\]\\])/g, "$1") : part;
}

export function aliasLabel(alias?: string | null): string | undefined {
  return alias?.split(":").at(-1)?.replace(/_/g, " ").replace(/([a-z0-9])([A-Z])/g, "$1 $2");
}

export function authorityTokens(text: string) {
  const found = [];
  for (const match of text.matchAll(qualified)) {
    const [, name, part] = match;
    if (name && authority.test(name) && (part.startsWith("[") || simpleCode.test(part))) {
      found.push({ token: match[0], authority: name, code: decodedCode(part) });
    }
  }
  return found;
}

/** Source is suitable for pasting into k.IM. Display-only fallbacks never reach the clipboard. */
export function formatExpression(text: string, terms?: AuthorityTerms, form: "display" | "source" | "label" = "display"): string {
  return text.replace(qualified, (token, name: string | undefined, part: string | undefined, offset: number) => {
    if (!name || !part) return token;
    if (!authority.test(name)) {
      if (form !== "label" || part.startsWith("[")) return token;
      const words = aliasLabel(part)!;
      return offset && !/^[A-Z]{2}/.test(words) ? words[0].toLowerCase() + words.slice(1) : words;
    }
    if (!part.startsWith("[") && !simpleCode.test(part)) return token;
    const term = terms?.get(token);
    if (form === "source") return term?.alias || token;
    const label = term?.label && term.label !== token && term.label !== part && term.label !== decodedCode(part)
      ? term.label : aliasLabel(term?.alias);
    if (form === "label" && label) return label;
    if (term?.alias) return term.alias;
    if (token.length <= 48 && !/[{}]/.test(part)) return token;
    return form === "label" ? label || name + " identity" : "‹" + (label || name + " identity") + "›";
  });
}

import { parseDocument, visit } from "yaml";

/** JSON number tokens whose original decimal would change if converted to a JavaScript number. */
export class RuleNumber {
  constructor(readonly text: string) {
    if (!/^-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?$/.test(text)) throw new Error("Enter a decimal number.");
  }
}

export function readRule(text: string): unknown {
  const document = parseDocument(text, { schema: "json" });
  if (document.errors.length) throw document.errors[0];
  visit(document, { Scalar(_, scalar) {
    if (typeof scalar.value === "number" && scalar.source && String(scalar.value) !== scalar.source)
      scalar.value = new RuleNumber(scalar.source);
  } });
  return document.toJS();
}

export function writeRule(value: unknown): string {
  if (value instanceof RuleNumber) return value.text;
  if (Array.isArray(value)) return "[" + value.map(writeRule).join(",") + "]";
  if (value && typeof value === "object")
    return "{" + Object.entries(value).map(([k, v]) => JSON.stringify(k) + ":" + writeRule(v)).join(",") + "}";
  return JSON.stringify(value);
}

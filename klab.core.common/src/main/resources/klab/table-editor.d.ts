export interface TablePreview {
  columns: Array<{position:number;label:string;candidate:string;missing:number}>;
  rows:number; truncated:boolean; type?:string; coverage?:string; invocation?:string; problem?:string
}
export function mountTableEditor(host: HTMLElement,
  initial: {adapter:string; parameters: Record<string, unknown>; schema?:string; filename?:string; readOnly:boolean; autoRead?:boolean},
  changed: (values:Record<string,string>)=>void,
  preview: (parameters:Record<string,string>,invocation:Record<string,string>|null)=>Promise<TablePreview>
): {lock: (value:boolean)=>void; setFile: (name:string)=>void; destroy: ()=>void}

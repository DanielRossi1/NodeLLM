// Identifiers preserve strings/legacy booleans and canonicalize only parsed safe integers.
export function identifier(value){
  if(typeof value!=='string'&&typeof value!=='boolean'&&!Number.isSafeInteger(value))throw Error('id must be a string, boolean or safe integer');
  const text=String(value);if(!text||text.length>40)throw Error('id needs 1 to 40 characters');return text;
}

// Outcome text of an approval card. Pure functions: no DOM, so the check runs in Node.
// The reasons match the texts the gateway writes when a call never starts (ToolApprovalWindow).
const reasons=[[/^The user denied /,'Denied'],[/^No answer within /,'Expired'],[/^Access to .+ ended before it ran/,'Access ended']];
export const cancelledLabel=(text)=>reasons.find(([pattern])=>pattern.test(String(text??'')))?.[1]??'Cancelled';
const pad=(value)=>String(value).padStart(2,'0');
// The server sends epoch milliseconds; the card shows the phone-local clock time, as the user reads it.
export function expiryText(epochMillis){
  if(typeof epochMillis!=='number'||!Number.isFinite(epochMillis))return null;
  const date=new Date(epochMillis);
  return `Expires at ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

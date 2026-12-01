/** Pure rules for client key names and deletion; the admin UI wires them, tools/admin_identity_checks.mjs tests them. */

/** The userId of the stored key whose display name equals [name] (case-insensitive), or null. */
export function userForName(clients, name) {
  const wanted = String(name).trim().toLowerCase();
  const match = clients.find(client => String(client.name || client.userId).toLowerCase() === wanted);
  return match ? match.userId : null;
}

/** True only when creating the key failed because its display name is already in use. */
export const nameTaken = error => error?.code === 'CLIENT_NAME_TAKEN';

/** The userId of the existing user named by a duplicate-name 409, or null. Attaching uses this id, not a cached list. */
export const existingUserOf = error => (nameTaken(error) && typeof error.details?.existingUserId === 'string') ? error.details.existingUserId : null;

/** Only a revoked or expired key's data may be deleted; the server refuses the rest with KEY_ACTIVE. */
export const purgeAllowed = status => status === 'REVOKED' || status === 'EXPIRED';

/** The purge choice is always explicit in the request; anything but a true boolean means forget only. */
export const forgetBody = purgeData => JSON.stringify({ purgeData: purgeData === true });

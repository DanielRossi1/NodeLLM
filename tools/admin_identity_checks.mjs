import assert from 'node:assert/strict';
import { existingUserOf, forgetBody, invalidControlOf, nameTaken, purgeAllowed, userForName } from '../web/admin-identity.js';

const clients = [
  { id: 'k1', userId: '6f1c0e52-0000-4000-8000-000000000001', name: 'Laptop' },
  { id: 'k2', userId: 'anna', name: null },
];
assert.equal(userForName(clients, '  laptop '), '6f1c0e52-0000-4000-8000-000000000001', 'Name match ignores case and spaces');
assert.equal(userForName(clients, 'anna'), 'anna', 'Legacy records without a name match by userId');
assert.equal(userForName(clients, 'tablet'), null, 'Unknown names have no existing user');
assert.equal(nameTaken({ code: 'CLIENT_NAME_TAKEN' }), true);
assert.equal(nameTaken({ code: 'ATTACH_TARGET_INVALID' }), false, 'Only a duplicate name offers the attach option');
assert.equal(nameTaken(undefined), false);
assert.equal(forgetBody(true), '{"purgeData":true}');
assert.equal(forgetBody(false), '{"purgeData":false}');
assert.equal(forgetBody('yes'), '{"purgeData":false}', 'Only a real true purges data');
assert.equal(forgetBody(undefined), '{"purgeData":false}');
// BUG-G2: the attach target comes from the 409 body, so a stale cached list cannot block attaching.
assert.equal(existingUserOf({ code: 'CLIENT_NAME_TAKEN', details: { existingUserId: 'owner-7' } }), 'owner-7', 'Attach target is the owner named by the 409');
assert.equal(existingUserOf({ code: 'CLIENT_NAME_TAKEN', details: {} }), null, 'A 409 without an owner gives no target');
assert.equal(existingUserOf({ code: 'ATTACH_TARGET_INVALID', details: { existingUserId: 'x' } }), null, 'Only a duplicate-name 409 names a target');
// Purge: only revoked or expired keys may delete their data, as the server also enforces.
assert.equal(purgeAllowed('REVOKED'), true);
assert.equal(purgeAllowed('EXPIRED'), true);
assert.equal(purgeAllowed('ACTIVE'), false, 'An active key cannot purge its data');
assert.equal(purgeAllowed('SUSPENDED'), false);
assert.equal(purgeAllowed('RESERVED'), false);
// A rejected key form names the field; the form marks that control. Only known form fields map to a control.
assert.equal(invalidControlOf({ code: 'INVALID_SETTINGS', details: { field: 'expiresAt' } }), 'client-expiry');
assert.equal(invalidControlOf({ code: 'INVALID_SETTINGS', details: { field: 'priority' } }), 'client-priority');
assert.equal(invalidControlOf({ code: 'INVALID_SETTINGS', details: { field: 'maximumTokens' } }), 'client-maximum');
assert.equal(invalidControlOf({ code: 'INVALID_SETTINGS', details: { field: 'dailyTokenLimit' } }), 'client-daily');
assert.equal(invalidControlOf({ code: 'INVALID_SETTINGS', details: { field: 'userId' } }), 'client-user');
assert.equal(invalidControlOf({ code: 'INVALID_SETTINGS', details: { field: 'toString' } }), null, 'Inherited names are not form fields');
assert.equal(invalidControlOf({ code: 'INVALID_SETTINGS', details: {} }), null, 'A reply without a field marks nothing');
assert.equal(invalidControlOf({ code: 'CLIENT_NAME_TAKEN', details: { field: 'expiresAt' } }), null, 'Only INVALID_SETTINGS marks a field');
console.log('Admin identity checks passed: name matching, duplicate-name 409 only, attach target from the 409 body, explicit purge flag defaults to false, purge only for revoked or expired keys, named field of a rejected key form');

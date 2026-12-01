// Regressions: a cancelled approval is labelled Denied, Expired or Access ended from the server's reason text,
// a waiting approval shows its expiry clock time, and other cancellations keep the generic label.
import assert from 'node:assert/strict';
import {cancelledLabel, expiryText} from '../web/tool-outcome.js';

assert.equal(cancelledLabel('The user denied code.run on notes.txt. Nothing was changed; do not say that it was done.'), 'Denied');
assert.equal(cancelledLabel('No answer within 15 minutes, so code.run did not run. Nothing was changed.'), 'Expired');
assert.equal(cancelledLabel('Access to project.write_file on a.txt ended before it ran. Nothing was changed.'), 'Access ended');
assert.equal(cancelledLabel('Service stopped: no tools are repeated automatically.'), 'Cancelled');
assert.equal(cancelledLabel(undefined), 'Cancelled');

const epoch = new Date(2026, 10, 25, 9, 5).getTime(); // local 09:05 on any host time zone
assert.equal(expiryText(epoch), 'Expires at 09:05');
assert.equal(expiryText(new Date(2026, 10, 25, 23, 59).getTime()), 'Expires at 23:59');
assert.equal(expiryText(undefined), null);
assert.equal(expiryText('1700000000000'), null);
assert.equal(expiryText(Number.NaN), null);
assert.match(expiryText(Date.now()), /^Expires at \d{2}:\d{2}$/);

console.log('Approval outcome checks passed: Denied, Expired and Access ended labels; expiry clock time');

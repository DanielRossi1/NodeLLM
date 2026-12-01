import assert from 'node:assert/strict';
import {throttleDelay} from '../web/poll-backoff.js';

// Only 429 is retried; every other error is rethrown by the callers.
const failure = (status, retryAfter = undefined, attempt = 0) => [Object.assign(new Error('x'), {status, retryAfter}), attempt];
assert.equal(throttleDelay(...failure(500)), null);
assert.equal(throttleDelay(new Error('network')), null);
assert.equal(throttleDelay(...failure(429, '7')), 7000);
assert.equal(throttleDelay(...failure(429, null)), 1000);
assert.equal(throttleDelay(...failure(429, '2', 1)), 4000);
assert.equal(throttleDelay(...failure(429, '2', 9)), 16000);
assert.equal(throttleDelay(...failure(429, '600', 3)), 30000);
console.log('Poll backoff checks passed: 429 honoured with Retry-After, exponential backoff capped at 30 s, other errors rethrown');

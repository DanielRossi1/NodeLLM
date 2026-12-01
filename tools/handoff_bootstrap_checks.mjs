// Production bootstrap/access modules; each scenario gets an isolated VM context.
import assert from 'node:assert/strict';
import {check} from './handoff_bootstrap_case.mjs';
for(const name of ['handoff-saved','handoff-empty','normal-saved','normal-empty','invalid-saved','invalid-empty','blocked-saved','blocked-empty']){
 const report=await check(name);assert.equal(report.passed,true,name);
}
console.log('Eight app bootstrap handoff/saved-access/fail-closed cases passed');

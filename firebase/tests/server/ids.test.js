// Uids in error messages that reach the logs: design §7.3 and §8.3 promise a 6-character prefix.
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { redact, redactError } from '../../functions/src/ids.js';

const UID = 'Xy7pQ2mN9sTkL4vB8cR1dF3gH5j2';

describe('redact', () => {
  it('cuts the uid in document paths, object names and encoded object URLs to 6 characters', () => {
    const out = redact([
      `5 NOT_FOUND: No document to update: projects/p/databases/(default)/documents/heycam_users/${UID}/blobs/0b1c`,
      `objects under heycam/u/${UID}/ survive deletion`,
      `refusing to delete prefix "heycam/u/${UID}/../"`,
      `DELETE https://storage.googleapis.com/storage/v1/b/x/o/heycam%2Fu%2F${UID}%2Fabc failed: 503`,
      `entitlements/${UID} purges/${UID}-all`,
    ].join('\n'));
    assert.doesNotMatch(out, new RegExp(UID));
    assert.match(out, /documents\/heycam_users\/Xy7pQ2\/blobs\/0b1c$/m);
    assert.match(out, /^objects under heycam\/u\/Xy7pQ2\/ survive deletion$/m);
    assert.match(out, /"heycam\/u\/Xy7pQ2\/\.\.\/"$/m);
    assert.match(out, /heycam%2Fu%2FXy7pQ2%2Fabc failed/);
    assert.match(out, /^entitlements\/Xy7pQ2 purges\/Xy7pQ2$/m);
  });

  it('leaves other text alone', () => {
    assert.equal(redact('maintenance steps failed: slice'), 'maintenance steps failed: slice');
    assert.equal(redact('heycam_users has 3 docs'), 'heycam_users has 3 docs');
  });

  it('redactError keeps the code and shortens the message and the stack', () => {
    const r = redactError(Object.assign(new Error(`No document to update: heycam_users/${UID}`), { code: 5 }));
    assert.equal(r.code, 5);
    assert.equal(r.message, 'No document to update: heycam_users/Xy7pQ2');
    assert.doesNotMatch(r.stack, new RegExp(UID));
    assert.match(r.stack, /heycam_users\/Xy7pQ2/);
  });
});

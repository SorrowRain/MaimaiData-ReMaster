import { createPrivateKey, createPublicKey, generateKeyPairSync, sign, verify } from 'node:crypto';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const domain = Buffer.from('remaidata-v1\n', 'utf8');
const [command, ...args] = process.argv.slice(2);

function validHeader(value, audience) {
  return value && typeof value === 'object' && !Array.isArray(value) &&
    Number.isSafeInteger(value.schemaVersion) && value.schemaVersion >= 1 &&
    Number.isSafeInteger(value.configVersion) && value.configVersion > 0 &&
    ['bootstrap', 'config'].includes(value.audience) && (!audience || value.audience === audience) &&
    (value.minAppVersion === undefined || value.minAppVersion === null || typeof value.minAppVersion === 'string') &&
    (value.issuedAt === undefined || value.issuedAt === null || typeof value.issuedAt === 'string');
}

function decodeBase64(value) {
  if (typeof value !== 'string') throw new Error('Invalid Base64');
  const bytes = Buffer.from(value, 'base64');
  if (!bytes.length || bytes.toString('base64') !== value) throw new Error('Invalid Base64');
  return bytes;
}

try {
  if (command === 'keygen' && args.length <= 1) {
    const dir = args[0] ?? '.';
    mkdirSync(dir, { recursive: true });
    const { privateKey, publicKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
    const publicBase64 = publicKey.export({ type: 'spki', format: 'der' }).toString('base64');
    writeFileSync(join(dir, 'private.pem'), privateKey.export({ type: 'pkcs8', format: 'pem' }), { mode: 0o600, flag: 'wx' });
    writeFileSync(join(dir, 'public_spki_b64.txt'), publicBase64 + '\n', { flag: 'wx' });
    console.log(publicBase64);
  } else if (command === 'sign' && args.length === 4) {
    const [input, privatePath, keyId, output] = args;
    const signedBytes = readFileSync(input);
    const text = new TextDecoder('utf-8', { fatal: true }).decode(signedBytes);
    const data = JSON.parse(text);
    if (!keyId || signedBytes.includes(0) || !validHeader(data) || !data.payload || typeof data.payload !== 'object' || Array.isArray(data.payload)) throw new Error('Invalid signed payload');
    const key = createPrivateKey(readFileSync(privatePath));
    if (key.asymmetricKeyType !== 'ec' || key.asymmetricKeyDetails?.namedCurve !== 'prime256v1') throw new Error('Expected a P-256 key');
    const message = Buffer.concat([domain, signedBytes]);
    const signature = sign('sha256', message, { key, dsaEncoding: 'der' });
    if (!verify('sha256', message, createPublicKey(key), signature)) throw new Error('Self-verification failed');
    writeFileSync(output, JSON.stringify({ keyId, signed: signedBytes.toString('base64'), signature: signature.toString('base64') }, null, 2) + '\n');
  } else if (command === 'verify' && args.length === 3) {
    const [input, publicBase64, audience] = args;
    if (!['bootstrap', 'config'].includes(audience)) throw new Error('Invalid audience');
    const envelope = JSON.parse(readFileSync(input, 'utf8'));
    if (typeof envelope.keyId !== 'string' || !envelope.keyId) throw new Error('Invalid keyId');
    const signedBytes = decodeBase64(envelope.signed);
    const signature = decodeBase64(envelope.signature);
    const key = createPublicKey({ key: decodeBase64(publicBase64), format: 'der', type: 'spki' });
    if (key.asymmetricKeyType !== 'ec' || key.asymmetricKeyDetails?.namedCurve !== 'prime256v1') throw new Error('Expected a P-256 key');
    if (signedBytes.includes(0) || !verify('sha256', Buffer.concat([domain, signedBytes]), key, signature)) throw new Error('Invalid signature');
    const header = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(signedBytes));
    if (!validHeader(header, audience)) throw new Error('Invalid header');
    console.log('Verified');
  } else {
    throw new Error('Usage: keygen [outDir] | sign <input.json> <private.pem> <keyId> <output.json> | verify <envelope.json> <publicKeySpkiBase64> <expectedAudience>');
  }
} catch (error) {
  console.error(error.message);
  process.exitCode = 1;
}

// `npm run api:generate` rewrites the generated API files, `npm run api:check` verifies them.
import { resolve } from 'node:path';
import { run } from '../tools/api/generate.ts';

const root = resolve(import.meta.dirname, '..');
// docs/ is mounted read-only at /docs in the container, next to the frontend folder at /app.
const openapi = process.env['SHIPCHECK_OPENAPI'] ?? resolve(root, '../docs/api.openapi.yaml');
const { exitCode, messages } = await run(root, openapi, process.argv.includes('--check'));
for (const message of messages) console.log(message);
process.exitCode = exitCode;

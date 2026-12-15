// `make licenses`: the shipped dependency inventory on stdout, and nothing else (errors go to stderr).
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { buildInventory, renderInventory } from '../tools/licenses/inventory.ts';

const lock = JSON.parse(
  readFileSync(resolve(import.meta.dirname, '../package-lock.json'), 'utf8'),
) as Parameters<typeof buildInventory>[0];
const inventory = buildInventory(lock);
for (const error of inventory.errors) console.error(`licenses: ${error}`);
if (inventory.errors.length > 0) {
  process.exitCode = 1;
} else {
  process.stdout.write(renderInventory(inventory));
}

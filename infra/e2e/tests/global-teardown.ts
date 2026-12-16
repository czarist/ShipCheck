import { api } from './support';

// Once, after the last test: whatever project is left under our name (a failed step can leave one) goes away with its runs.
export default async function globalTeardown(): Promise<void> {
  const old = await api('GET', '/projects?limit=100');
  for (const project of old.json?.items ?? []) if (String(project.name).startsWith('e2e-')) await api('DELETE', `/projects/${project.id}`);
}

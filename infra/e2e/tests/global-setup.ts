import { api } from './support';

// Once per run (a failed test restarts the worker, so this cannot live in beforeAll): projects of an earlier run that did not end
// (their name says they are ours) are removed through the API, with their runs.
export default async function globalSetup(): Promise<void> {
  const old = await api('GET', '/projects?limit=100');
  for (const project of old.json?.items ?? []) if (String(project.name).startsWith('e2e-')) await api('DELETE', `/projects/${project.id}`);
}

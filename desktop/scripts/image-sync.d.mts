export const DEPENDENCY_SECTIONS: readonly string[];
export function canonical(value: unknown): string;
export function dependencySections(pkg: Record<string, unknown>): Record<string, unknown>;
export function lockWithoutRootVersion(lock: Record<string, unknown>): Record<string, unknown>;
export interface InstallFiles {
  packageJson: string;
  lock: string;
}
export function compareInstall(
  mounted: InstallFiles,
  baked: InstallFiles,
): { same: true } | { same: false; what: string };

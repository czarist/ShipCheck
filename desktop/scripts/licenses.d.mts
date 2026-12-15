export interface LockEntry {
  version: string;
  license?: string;
  dependencies?: Record<string, string>;
  optionalDependencies?: Record<string, string>;
}

export interface PackageLock {
  packages?: Record<string, LockEntry>;
}

export const HEADER: string;
export function buildInventory(
  packageJson: { dependencies?: Record<string, string> },
  lock: PackageLock,
): string;

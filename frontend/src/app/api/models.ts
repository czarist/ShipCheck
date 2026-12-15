import type { components } from './generated/schema';

// Wire types of docs/api.openapi.yaml. Enum members are typed as in the contract, but the client
// never validates them at run time: an unknown value (a new health status, a new error code) is
// passed through and handled as "unknown" by the UI, as the contract's client rules require.
export type Health = components['schemas']['Health'];
export type VersionInfo = components['schemas']['VersionInfo'];
export type Settings = components['schemas']['Settings'];
export type SettingsUpdate = components['schemas']['SettingsUpdate'];

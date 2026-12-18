import type { components, operations } from './generated/schema';

// Wire types of docs/api.openapi.yaml. Enum members are typed as in the contract, but the client
// never validates them at run time: an unknown value (a new health status, a new error code, a new
// run status) is passed through and handled as "unknown" by the UI, as the contract's client rules require.
type Schemas = components['schemas'];

export type Health = Schemas['Health'];
export type VersionInfo = Schemas['VersionInfo'];
export type Settings = Schemas['Settings'];
export type SettingsUpdate = Schemas['SettingsUpdate'];

export type Project = Schemas['Project'];
export type ProjectList = Schemas['ProjectList'];
export type Run = Schemas['Run'];
export type RunList = Schemas['RunList'];
export type RunModule = Schemas['RunModule'];
export type RunInput = Schemas['RunInput'];
export type InputKind = Schemas['InputKind'];
export type StartRunInput = Schemas['StartRun']['input'];
export type Finding = Schemas['Finding'];
export type FindingList = Schemas['FindingList'];
export type Severity = Schemas['Severity'];
export type Artifact = Schemas['Artifact'];
export type ArtifactList = Schemas['ArtifactList'];
export type Module = Schemas['Module'];
export type ModuleList = Schemas['ModuleList'];
export type ModuleResult = Schemas['ModuleResult'];
export type BuildIntegritySummary = Schemas['BuildIntegritySummary'];
export type BuildIntegrityStatuses = Schemas['BuildIntegrityStatuses'];
export type InputSequenceSummary = Schemas['InputSequenceSummary'];
export type InputSequenceEntry = Schemas['InputSequenceEntry'];
export type InputSequenceControl = Schemas['InputSequenceControl'];
export type InputSequenceThresholds = Schemas['InputSequenceThresholds'];
export type PerformanceBudgetSummary = Schemas['PerformanceBudgetSummary'];
export type PerformanceBudgetEntry = Schemas['PerformanceBudgetEntry'];
export type PerformanceBudgetScene = Schemas['PerformanceBudgetScene'];
export type PerformanceBudgetBudget = Schemas['PerformanceBudgetBudget'];
export type AudioCuesSummary = Schemas['AudioCuesSummary'];
export type AudioCuesEntry = Schemas['AudioCuesEntry'];
export type AudioCuesCue = Schemas['AudioCuesCue'];
export type AudioCuesThresholds = Schemas['AudioCuesThresholds'];
export type UiContrastSummary = Schemas['UiContrastSummary'];
export type UiContrastEntry = Schemas['UiContrastEntry'];
export type UiContrastItem = Schemas['UiContrastItem'];
export type UiContrastScreen = Schemas['UiContrastScreen'];
export type UiContrastThresholds = Schemas['UiContrastThresholds'];
export type LayoutStressSummary = Schemas['LayoutStressSummary'];
export type LayoutStressEntry = Schemas['LayoutStressEntry'];
export type LayoutStressLayout = Schemas['LayoutStressLayout'];
export type LayoutStressItem = Schemas['LayoutStressItem'];
export type LayoutStressSafeArea = Schemas['LayoutStressSafeArea'];
export type LayoutStressThresholds = Schemas['LayoutStressThresholds'];
export type SessionStabilitySummary = Schemas['SessionStabilitySummary'];
export type SessionStabilityEntry = Schemas['SessionStabilityEntry'];
export type SessionStabilityResource = Schemas['SessionStabilityResource'];
export type SessionStabilityThresholds = Schemas['SessionStabilityThresholds'];
export type SessionStabilityLabels = Schemas['SessionStabilityLabels'];
export type AiReportPreview = Schemas['AiReportPreview'];
export type AiReport = Schemas['AiReport'];

type Query<K extends keyof operations> = NonNullable<operations[K]['parameters']['query']>;
export type ProjectsQuery = Query<'listProjects'>;
export type RunsQuery = Query<'listRuns'>;
export type FindingsQuery = Query<'listFindings'>;
export type ArtifactsQuery = Query<'listArtifacts'>;

export type ProjectSort = NonNullable<ProjectsQuery['sort']>;
export type FindingSort = NonNullable<FindingsQuery['sort']>;
export type ArtifactSort = NonNullable<ArtifactsQuery['sort']>;

using UnrealBuildTool;

// The engine-free core of the exporter (Public/Core, Private/Core): standard library only, no exceptions, no RTTI. The module
// exists so that Unreal compiles those files; the one engine include is Private/ShipCheckCoreModule.cpp.
public class ShipCheckCore : ModuleRules
{
	public ShipCheckCore(ReadOnlyTargetRules Target) : base(Target)
	{
		Type = ModuleType.CPlusPlus;
		PCHUsage = PCHUsageMode.NoPCHs;
		bUseUnity = false;
		bEnableExceptions = false;
		bUseRTTI = false;

		PublicDependencyModuleNames.AddRange(new string[] { "Core" });
	}
}

using UnrealBuildTool;

// The editor seam: the manifest commandlet, the UI export command and the widget reader. It never loads in a game.
public class ShipCheckEditor : ModuleRules
{
	public ShipCheckEditor(ReadOnlyTargetRules Target) : base(Target)
	{
		Type = ModuleType.CPlusPlus;
		PCHUsage = PCHUsageMode.NoPCHs;
		bUseUnity = false;
		bEnableExceptions = false;
		bUseRTTI = false;

		PublicDependencyModuleNames.AddRange(new string[] { "Core", "CoreUObject", "Engine", "ShipCheckCore", "ShipCheckRuntime" });
		PrivateDependencyModuleNames.AddRange(new string[] { "Slate", "SlateCore", "UMG", "UnrealEd" });
	}
}

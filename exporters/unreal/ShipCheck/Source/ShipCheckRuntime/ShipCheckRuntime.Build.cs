using UnrealBuildTool;

// The runtime seam: the game-thread subsystem, the input pre-processor, the Blueprint library and the settings. A Shipping
// build leaves the capture out unless the developer sets the environment variable SHIPCHECK_RELEASE_CAPTURE to 1 for the build
// (the compile-time opt-in); the game then also needs the bAllowInRelease setting (docs/exporters.md 13.6, EX-13).
public class ShipCheckRuntime : ModuleRules
{
	public ShipCheckRuntime(ReadOnlyTargetRules Target) : base(Target)
	{
		Type = ModuleType.CPlusPlus;
		PCHUsage = PCHUsageMode.NoPCHs;
		bUseUnity = false;
		bEnableExceptions = false;
		bUseRTTI = false;

		PublicDependencyModuleNames.AddRange(new string[] { "Core", "CoreUObject", "Engine", "DeveloperSettings", "ShipCheckCore" });
		PrivateDependencyModuleNames.AddRange(new string[] { "Slate", "SlateCore", "InputCore", "ApplicationCore", "EnhancedInput" });

		if (Target.Configuration == UnrealTargetConfiguration.Shipping && System.Environment.GetEnvironmentVariable("SHIPCHECK_RELEASE_CAPTURE") == "1")
		{
			PublicDefinitions.Add("SHIPCHECK_RELEASE_CAPTURE=1");
		}
	}
}

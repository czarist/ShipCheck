#include "CoreMinimal.h"
#include "Runtime/Launch/Resources/Version.h"
#include "Misc/Paths.h"
#include "UObject/UObjectGlobals.h"
#include "Misc/Parse.h"
#include "HAL/IConsoleManager.h"
#include "Modules/ModuleManager.h"
#include "ShipCheckSettings.h"
#include "ShipCheckWidgetReader.h"

DEFINE_LOG_CATEGORY_STATIC(LogShipCheckEditor, Log, All);

namespace
{
	// `ShipCheck.ExportUi [out=<folder>] [formats=ui_contrast,layout_stress] [strict]`: the UI contrast and layout stress files of
	// the screens in the settings, below the project's Saved folder. The messages go to the log; nothing is saved but the files.
	void ExportUi(const TArray<FString>& Args)
	{
		FString Joined;
		for (const FString& Arg : Args)
		{
			Joined += Arg + TEXT(" ");
		}
		FString Out;
		FString Formats;
		FParse::Value(*Joined, TEXT("out="), Out);
		FParse::Value(*Joined, TEXT("formats="), Formats);

		const UShipCheckSettings* Settings = GetDefault<UShipCheckSettings>();
		shipcheck::exporters::seam::UiArgs UiArguments;
		UiArguments.settingsJson = std::string(TCHAR_TO_UTF8(*Settings->UiJson));
		UiArguments.base = std::string(TCHAR_TO_UTF8(*FPaths::ConvertRelativePathToFull(FPaths::ProjectSavedDir())));
		UiArguments.out = std::string(TCHAR_TO_UTF8(*Out));
		UiArguments.engine = "unreal " + std::to_string(ENGINE_MAJOR_VERSION) + "." + std::to_string(ENGINE_MINOR_VERSION) + "." + std::to_string(ENGINE_PATCH_VERSION);
		UiArguments.strict = FParse::Param(*Joined, TEXT("strict"));
		const auto Say = [](const std::string& Line) { UE_LOG(LogShipCheckEditor, Display, TEXT("%s"), UTF8_TO_TCHAR(Line.c_str())); };
		if (!shipcheck::exporters::seam::UiRun::ParseFormats(std::string(TCHAR_TO_UTF8(*Formats)), UiArguments.formats, Say))
		{
			UE_LOG(LogShipCheckEditor, Display, TEXT("shipcheck: ShipCheck.ExportUi refused the formats and exported nothing"));
			return;
		}
		FShipCheckWidgetReader Reader(Settings);
		const int Code = shipcheck::exporters::seam::UiRun::Run(
			UiArguments, Reader, Say);
		UE_LOG(LogShipCheckEditor, Display, TEXT("shipcheck: ShipCheck.ExportUi finished with code %d"), Code);
	}
}

class FShipCheckEditorModule : public IModuleInterface
{
public:
	virtual void StartupModule() override
	{
		UiCommand = IConsoleManager::Get().RegisterConsoleCommand(
			TEXT("ShipCheck.ExportUi"), TEXT("Writes the UI contrast and layout stress files of the screens listed in the ShipCheck settings."),
			FConsoleCommandWithArgsDelegate::CreateLambda([](const TArray<FString>& Args) { ExportUi(Args); }), ECVF_Default);
	}

	virtual void ShutdownModule() override
	{
		if (UiCommand != nullptr)
		{
			IConsoleManager::Get().UnregisterConsoleObject(UiCommand);
			UiCommand = nullptr;
		}
	}

private:
	IConsoleCommand* UiCommand = nullptr;
};

IMPLEMENT_MODULE(FShipCheckEditorModule, ShipCheckEditor)

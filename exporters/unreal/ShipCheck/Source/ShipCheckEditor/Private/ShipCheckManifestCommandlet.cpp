#include "ShipCheckManifestCommandlet.h"
#include "Misc/Paths.h"
#include "UObject/UObjectGlobals.h"
#include "Misc/Parse.h"

#include "EditorPlain/ManifestRun.h"
#include "ShipCheckSettings.h"

DEFINE_LOG_CATEGORY_STATIC(LogShipCheckManifest, Log, All);

UShipCheckManifestCommandlet::UShipCheckManifestCommandlet()
{
	IsClient = false;
	IsEditor = false;
	IsServer = false;
	LogToConsole = true;
}

int32 UShipCheckManifestCommandlet::Main(const FString& Params)
{
	FString Folder;
	FString Platform;
	FString Name;
	FString Version;
	FParse::Value(*Params, TEXT("ShipCheckBuild="), Folder);
	FParse::Value(*Params, TEXT("ShipCheckPlatform="), Platform);
	FParse::Value(*Params, TEXT("ShipCheckName="), Name);
	FParse::Value(*Params, TEXT("ShipCheckVersion="), Version);

	shipcheck::exporters::seam::ManifestArgs Args;
	Args.root = std::string(TCHAR_TO_UTF8(*FPaths::ConvertRelativePathToFull(Folder)));
	Args.settingsJson = std::string(TCHAR_TO_UTF8(*GetDefault<UShipCheckSettings>()->ManifestJson));
	Args.platform = std::string(TCHAR_TO_UTF8(*Platform));
	Args.name = std::string(TCHAR_TO_UTF8(*Name));
	Args.version = std::string(TCHAR_TO_UTF8(*Version));
	if (Folder.IsEmpty())
	{
		Args.root.clear();
	}
	return shipcheck::exporters::seam::ManifestRun::Run(
		Args, [](const std::string& Line) { UE_LOG(LogShipCheckManifest, Display, TEXT("%s"), UTF8_TO_TCHAR(Line.c_str())); });
}

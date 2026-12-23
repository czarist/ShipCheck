#pragma once

#include "CoreMinimal.h"
#include "Engine/DeveloperSettings.h"
#include "ShipCheckSettings.generated.h"

class UInputAction;

// The engine-native settings of the exporter (Project Settings, Plugins, ShipCheck). They are not a ShipCheck format: the
// JSON texts below are the options of the exporters as the README of the plugin lists them, and nothing is written from them
// until a capture or an export is asked for.
UCLASS(Config = ShipCheck, DefaultConfig)
class SHIPCHECKRUNTIME_API UShipCheckSettings : public UDeveloperSettings
{
	GENERATED_BODY()

public:
	// The capture options (kinds, folder, scenes, budget, stability, input, audio).
	UPROPERTY(Config, EditAnywhere, Category = "Capture")
	FString CaptureJson;

	// Start a capture when the game starts. Off by default: nothing starts on its own.
	UPROPERTY(Config, EditAnywhere, Category = "Capture")
	bool bCaptureAutostart = false;

	// The second opt-in of a Shipping build (the first is the build setting that compiles the capture in).
	UPROPERTY(Config, EditAnywhere, Category = "Capture")
	bool bAllowInRelease = false;

	// The input actions whose value after the modifiers is read for `applied`, by the name of the asset.
	UPROPERTY(Config, EditAnywhere, Category = "Capture")
	TArray<TObjectPtr<UInputAction>> InputActions;

	// The rules of the build manifest.
	UPROPERTY(Config, EditAnywhere, Category = "Build manifest")
	FString ManifestJson;

	// The screens, resolutions and options of the UI exports.
	UPROPERTY(Config, EditAnywhere, Category = "UI")
	FString UiJson;

	// The marks of the UI exports: the path of a widget in its tree to the JSON text of its marks.
	UPROPERTY(Config, EditAnywhere, Category = "UI")
	TMap<FString, FString> Marks;
};

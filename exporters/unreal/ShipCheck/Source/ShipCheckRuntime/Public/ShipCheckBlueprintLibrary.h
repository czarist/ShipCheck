#pragma once

#include "CoreMinimal.h"
#include "Kismet/BlueprintFunctionLibrary.h"
#include "ShipCheckBlueprintLibrary.generated.h"

// The calls a game makes (docs/exporters.md 3.4 to 3.7, 13.6). Always compiled, so the game's code builds in every
// configuration; with no capture running (a Shipping build without the opt-in, or before the subsystem started) every call does
// nothing. Every call may come from any thread: it leaves a small plain record in a bounded queue that the game thread reads
// once a frame, in arrival order, and a full queue drops the new record and counts it. There is no engine-wide hook that sees
// every sound: the game calls Cue where it plays one and Visual where it shows the icon, caption or flash. The problems of a
// start or a stop are written to the log (a call from another thread has no answer to give).
UCLASS()
class SHIPCHECKRUNTIME_API UShipCheckBlueprintLibrary : public UBlueprintFunctionLibrary
{
	GENERATED_BODY()

public:
	// Starts the captures; `OptionsJson` (may be empty) overrides the settings.
	UFUNCTION(BlueprintCallable, Category = "ShipCheck")
	static void StartSession(const FString& OptionsJson);

	UFUNCTION(BlueprintCallable, Category = "ShipCheck")
	static void StopSession();

	// The sound of the cue Id started now, from Direction (0 to 8, 0 none).
	UFUNCTION(BlueprintCallable, Category = "ShipCheck")
	static void Cue(const FString& Id, int32 Direction);

	UFUNCTION(BlueprintCallable, Category = "ShipCheck")
	static void Visual(const FString& Id, int32 Direction);

	// The latest value of a counter of the game's own (session stability).
	UFUNCTION(BlueprintCallable, Category = "ShipCheck")
	static void Counter(const FString& Id, int64 Value);

	// A raw input value the game feeds itself, by the device and control names of the input mapping.
	UFUNCTION(BlueprintCallable, Category = "ShipCheck")
	static void InputValue(const FString& Device, const FString& Control, double Value);

	// What the game used for a control that declares `{"call": true}`.
	UFUNCTION(BlueprintCallable, Category = "ShipCheck")
	static void RecordApplied(const FString& Device, const FString& Control, double Value);

	// A scene marker by the package path of a map (the table `scenes` of the settings gives its id).
	UFUNCTION(BlueprintCallable, Category = "ShipCheck")
	static void MarkScene(const FString& MapPath);

	// Whether the capture code is in this build (false in a Shipping build without the opt-in).
	UFUNCTION(BlueprintPure, Category = "ShipCheck")
	static bool IsCaptureCompiledIn();
};

#pragma once

#include "CoreMinimal.h"
#include "Subsystems/GameInstanceSubsystem.h"
#include "ShipCheckSubsystem.generated.h"

class UWorld;
struct FShipCheckState;

// The game-thread owner of the runtime capture (docs/exporters.md 13.6, 13.7). Nothing starts on its own: the command-line
// switch -ShipCheckCapture, the setting bCaptureAutostart or a call of the Blueprint library asks for a capture, and a Shipping
// build also needs the compile-time opt-in and bAllowInRelease. Once a frame, at the end of the frame, it reads the calls that
// other threads queued, hands the frame to the recorder and lets the recorder read what it needs from the engine.
UCLASS()
class SHIPCHECKRUNTIME_API UShipCheckSubsystem : public UGameInstanceSubsystem
{
	GENERATED_BODY()

public:
	virtual bool ShouldCreateSubsystem(UObject* Outer) const override;
	virtual void Initialize(FSubsystemCollectionBase& Collection) override;
	virtual void Deinitialize() override;

private:
	void EndFrame();
	void OnMapLoaded(UWorld* World);

	TSharedPtr<FShipCheckState> State;
};

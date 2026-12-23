#include "ShipCheckSubsystem.h"
#include "UObject/Package.h"
#include "Engine/World.h"
#include "Misc/Parse.h"
#include "Misc/CommandLine.h"
#include "CoreGlobals.h"

#include "Plain/Gate.h"

#if SHIPCHECK_CAPTURE

#include <algorithm>

#include "Core/Version.h"
#include "Framework/Application/SlateApplication.h"
#include "Misc/CoreDelegates.h"
#include "Plain/Backend.h"
#include "ShipCheckBus.h"
#include "ShipCheckInputProcessor.h"
#include "ShipCheckSettings.h"
#include "ShipCheckUnrealHost.h"
#include "UObject/UObjectGlobals.h"

DEFINE_LOG_CATEGORY_STATIC(LogShipCheck, Log, All);

// Everything the subsystem owns, so that no plain type is named in the header.
struct FShipCheckState
{
	FShipCheckState(const UShipCheckSettings* InSettings, UGameInstance* InInstance)
		: Host(InSettings, InInstance)
		, Backend(
			  Host, std::string(TCHAR_TO_UTF8(*InSettings->CaptureJson)), InSettings->bAllowInRelease,
			  [](const std::string& Line) { UE_LOG(LogShipCheck, Display, TEXT("%s"), UTF8_TO_TCHAR(Line.c_str())); })
	{
	}

	FShipCheckUnrealHost Host;
	shipcheck::exporters::seam::Backend Backend;
	TSharedPtr<FShipCheckInputProcessor> Input;
	bool bInputRegistered = false;
	FDelegateHandle EndFrameHandle;
	FDelegateHandle MapHandle;
};

#endif

// The class exists in every build, because Unreal's reflection code refers to its members; in a Shipping build without the
// opt-in the subsystem is never created and the bodies below are empty.
bool UShipCheckSubsystem::ShouldCreateSubsystem(UObject* Outer) const
{
	(void)Outer;
#if SHIPCHECK_CAPTURE
	// A dedicated server or a commandlet does nothing unless the switch asks for a capture.
	const bool bQuietHost = IsRunningCommandlet() || IsRunningDedicatedServer();
	return !bQuietHost || FParse::Param(FCommandLine::Get(), TEXT("ShipCheckCapture"));
#else
	return false;
#endif
}

void UShipCheckSubsystem::Initialize(FSubsystemCollectionBase& Collection)
{
	UGameInstanceSubsystem::Initialize(Collection);
#if SHIPCHECK_CAPTURE
	UE_LOG(LogShipCheck, Display, TEXT("ShipCheck exporter %s: Unreal Engine 5.9 target; core tested in CI; not verified in Unreal"),
		   UTF8_TO_TCHAR(shipcheck::exporters::Version::Value));
	const UShipCheckSettings* Settings = GetDefault<UShipCheckSettings>();
	State = MakeShared<FShipCheckState>(Settings, GetGameInstance());
	ShipCheckBus::Open();
	State->Input = MakeShared<FShipCheckInputProcessor>(&State->Backend.recorder());
	State->MapHandle = FCoreUObjectDelegates::PostLoadMapWithWorld.AddLambda([this](UWorld* World) { OnMapLoaded(World); });
	State->EndFrameHandle = FCoreDelegates::OnEndFrame.AddLambda([this]() { EndFrame(); });
	State->Backend.Boot(std::string(TCHAR_TO_UTF8(FCommandLine::Get())), Settings->bCaptureAutostart);
#endif
}

void UShipCheckSubsystem::Deinitialize()
{
#if SHIPCHECK_CAPTURE
	if (State.IsValid())
	{
		FCoreDelegates::OnEndFrame.Remove(State->EndFrameHandle);
		FCoreUObjectDelegates::PostLoadMapWithWorld.Remove(State->MapHandle);
		if (State->bInputRegistered && FSlateApplication::IsInitialized())
		{
			FSlateApplication::Get().UnregisterInputPreProcessor(State->Input);
		}
		State->Backend.Stop();
		ShipCheckBus::Close();
		State.Reset();
	}
#endif
	UGameInstanceSubsystem::Deinitialize();
}

void UShipCheckSubsystem::OnMapLoaded(UWorld* World)
{
#if SHIPCHECK_CAPTURE
	if (State.IsValid() && World != nullptr)
	{
		State->Host.SetMap(std::string(TCHAR_TO_UTF8(*World->GetOutermost()->GetName())));
	}
#else
	(void)World;
#endif
}

void UShipCheckSubsystem::EndFrame()
{
#if SHIPCHECK_CAPTURE
	if (!State.IsValid())
	{
		return;
	}
	ShipCheckBus::FCalls& Calls = ShipCheckBus::Calls();
	shipcheck::exporters::seam::Call Item;
	while (Calls.Pop(Item))
	{
		State->Backend.Apply(Item);
	}
	State->Backend.NoteDropped(Calls.TakeDropped());
	State->Backend.Frame(ShipCheckBus::NowMicros());
	// The pre-processor is registered while an input recording runs, and only then.
	const std::vector<std::string>& Kinds = State->Backend.recorder().Kinds();
	const bool bWantsInput = std::find(Kinds.begin(), Kinds.end(), "input") != Kinds.end() && FSlateApplication::IsInitialized();
	if (bWantsInput && !State->bInputRegistered)
	{
		FSlateApplication::Get().RegisterInputPreProcessor(State->Input);
		State->bInputRegistered = true;
	}
	else if (!bWantsInput && State->bInputRegistered && FSlateApplication::IsInitialized())
	{
		FSlateApplication::Get().UnregisterInputPreProcessor(State->Input);
		State->bInputRegistered = false;
	}
#endif
}

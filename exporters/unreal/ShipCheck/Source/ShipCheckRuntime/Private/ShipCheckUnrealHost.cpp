#include "ShipCheckUnrealHost.h"
#include "Misc/Paths.h"
#include "Misc/DateTime.h"
#include "HAL/PlatformMemory.h"

#if SHIPCHECK_CAPTURE

#include "Engine/GameInstance.h"
#include "Engine/LocalPlayer.h"
#include "EnhancedInputSubsystems.h"
#include "EnhancedPlayerInput.h"
#include "Framework/Application/SlateApplication.h"
#include "GameFramework/PlayerController.h"
#include "InputAction.h"
#include "Runtime/Launch/Resources/Version.h"
#include "ShipCheckBus.h"
#include "ShipCheckSettings.h"
#include "UObject/UObjectArray.h"

FShipCheckUnrealHost::FShipCheckUnrealHost(const UShipCheckSettings* InSettings, UGameInstance* InInstance) : Settings(InSettings), Instance(InInstance)
{
}

std::int64_t FShipCheckUnrealHost::Now()
{
	return ShipCheckBus::NowMicros();
}

bool FShipCheckUnrealHost::DebugBuild() const
{
	return !UE_BUILD_SHIPPING;
}

std::string FShipCheckUnrealHost::DataFolder() const
{
	return std::string(TCHAR_TO_UTF8(*FPaths::ConvertRelativePathToFull(FPaths::ProjectSavedDir())));
}

std::string FShipCheckUnrealHost::MapPath()
{
	return Map;
}

std::string FShipCheckUnrealHost::Engine() const
{
	return "unreal " + std::to_string(ENGINE_MAJOR_VERSION) + "." + std::to_string(ENGINE_MINOR_VERSION) + "." + std::to_string(ENGINE_PATCH_VERSION);
}

std::string FShipCheckUnrealHost::Stamp()
{
	return std::string(TCHAR_TO_UTF8(*FDateTime::UtcNow().ToString(TEXT("%Y%m%dT%H%M%S"))));
}

bool FShipCheckUnrealHost::RawInput() const
{
	return FSlateApplication::IsInitialized();
}

std::int64_t FShipCheckUnrealHost::Counter(const std::string& Source)
{
	if (Source == "memory_physical")
	{
		return static_cast<std::int64_t>(FPlatformMemory::GetStats().UsedPhysical);
	}
	if (Source == "memory_virtual")
	{
		return static_cast<std::int64_t>(FPlatformMemory::GetStats().UsedVirtual);
	}
	if (Source == "object_count")
	{
		return static_cast<std::int64_t>(GUObjectArray.GetObjectArrayNum());
	}
	return -1;
}

double FShipCheckUnrealHost::Applied(const std::string& Action)
{
	APlayerController* Controller = Instance != nullptr ? Instance->GetFirstLocalPlayerController() : nullptr;
	ULocalPlayer* Player = Controller != nullptr ? Controller->GetLocalPlayer() : nullptr;
	UEnhancedInputLocalPlayerSubsystem* Input = Player != nullptr ? Player->GetSubsystem<UEnhancedInputLocalPlayerSubsystem>() : nullptr;
	UEnhancedPlayerInput* PlayerInput = Input != nullptr ? Input->GetPlayerInput() : nullptr;
	if (PlayerInput == nullptr || Settings == nullptr)
	{
		return 0.0;
	}
	for (const TObjectPtr<UInputAction>& Candidate : Settings->InputActions)
	{
		if (Candidate != nullptr && Action == TCHAR_TO_UTF8(*Candidate->GetName()))
		{
			return static_cast<double>(PlayerInput->GetActionValue(Candidate).Get<float>());
		}
	}
	return 0.0;
}

#endif

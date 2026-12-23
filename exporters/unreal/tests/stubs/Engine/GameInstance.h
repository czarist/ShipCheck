// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "UObject/Object.h"
class UWorld;
class APlayerController;
class UGameInstance : public UObject {
public:
	APlayerController* GetFirstLocalPlayerController(const UWorld* World = nullptr) const;
};

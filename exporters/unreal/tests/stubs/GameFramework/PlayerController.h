// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "UObject/Object.h"
class ULocalPlayer;
class APlayerController : public UObject {
public:
	ULocalPlayer* GetLocalPlayer() const;
};

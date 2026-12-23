// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "CoreMinimal.h"
struct FDateTime {
	static FDateTime UtcNow();
	FString ToString(const TCHAR* Format) const;
};

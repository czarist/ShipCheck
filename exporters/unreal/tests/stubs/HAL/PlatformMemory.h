// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "CoreMinimal.h"
struct FPlatformMemoryStats {
	uint64 UsedPhysical;
	uint64 UsedVirtual;
};
struct FPlatformMemory {
	static FPlatformMemoryStats GetStats();
};

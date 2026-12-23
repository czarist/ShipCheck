// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "UObject/Object.h"
class UCommandlet : public UObject {
public:
	uint32 IsClient : 1;
	uint32 IsEditor : 1;
	uint32 IsServer : 1;
	uint32 LogToConsole : 1;
	virtual int32 Main(const FString& Params);
};

// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "UObject/Object.h"
class FSubsystemCollectionBase {};
class UGameInstance;
class USubsystem : public UObject {
public:
	virtual bool ShouldCreateSubsystem(UObject* Outer) const;
	virtual void Initialize(FSubsystemCollectionBase& Collection);
	virtual void Deinitialize();
};
class UGameInstanceSubsystem : public USubsystem {
public:
	UGameInstance* GetGameInstance() const;
};

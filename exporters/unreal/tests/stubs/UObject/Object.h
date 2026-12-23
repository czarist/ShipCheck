// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "UObject/ObjectPtr.h"
class UClass;
class UPackage;
class UObject {
public:
	FString GetName() const;
	UClass* GetClass() const;
	UPackage* GetOutermost() const;
};
#define UCLASS(...)
#define GENERATED_BODY()
#define UPROPERTY(...)
#define UFUNCTION(...)

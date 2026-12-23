// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "UObject/Class.h"
class UWorld;
template <typename T> const T* GetDefault();
template <typename T> UClass* LoadClass(UObject* Outer, const TCHAR* Name);
class FOnPostLoadMapWithWorld {
public:
	template <typename Functor> FDelegateHandle AddLambda(Functor&& /*Callable*/) { return FDelegateHandle(); }
	bool Remove(FDelegateHandle Handle);
};
struct FCoreUObjectDelegates {
	static FOnPostLoadMapWithWorld PostLoadMapWithWorld;
};

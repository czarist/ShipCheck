// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "CoreMinimal.h"
enum EConsoleVariableFlags : uint32 { ECVF_Default = 0 };
class IConsoleObject {};
class IConsoleCommand : public IConsoleObject {};
class FConsoleCommandWithArgsDelegate {
public:
	template <typename Functor> static FConsoleCommandWithArgsDelegate CreateLambda(Functor&& /*Callable*/) { return FConsoleCommandWithArgsDelegate(); }
};
class IConsoleManager {
public:
	static IConsoleManager& Get();
	IConsoleCommand* RegisterConsoleCommand(const TCHAR* Name, const TCHAR* Help, const FConsoleCommandWithArgsDelegate& Command, uint32 Flags = ECVF_Default);
	void UnregisterConsoleObject(IConsoleObject* Object, bool bKeepState = true);
};

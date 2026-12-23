// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "Framework/Application/IInputProcessor.h"
class FSlateApplication {
public:
	static bool IsInitialized();
	static FSlateApplication& Get();
	bool RegisterInputPreProcessor(TSharedPtr<IInputProcessor> InputProcessor, const int32 Index = INDEX_NONE);
	void UnregisterInputPreProcessor(TSharedPtr<IInputProcessor> InputProcessor);
};

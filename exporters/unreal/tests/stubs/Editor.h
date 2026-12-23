// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "Engine/World.h"
struct FWorldContext {
	UWorld* World() const;
};
class UEditorEngine {
public:
	FWorldContext& GetEditorWorldContext(bool bEnsureIsGWorld = false);
};
extern UEditorEngine* GEditor;

// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "Blueprint/WidgetTree.h"
#include "Engine/World.h"
#include "UObject/Casts.h"
class UUserWidget : public UObject {
public:
	UWidgetTree* WidgetTree;
	TSharedRef<SWidget> TakeWidget();
};
template <typename WidgetType, typename OwnerType> WidgetType* CreateWidget(OwnerType* OwningObject, UClass* WidgetClass);

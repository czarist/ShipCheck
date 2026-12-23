// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "Layout/Clipping.h"
#include "UObject/Object.h"
#include "Widgets/SWidget.h"
class UWidget : public UObject {
public:
	bool IsVisible() const;
	bool GetIsEnabled() const;
	EWidgetClipping GetClipping() const;
	float GetRenderOpacity() const;
	TSharedPtr<SWidget> GetCachedWidget() const;
};

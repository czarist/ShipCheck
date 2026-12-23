// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "Layout/Geometry.h"
#include "Layout/Visibility.h"
#include "Widgets/SWidget.h"
struct FArrangedWidget {
	TSharedRef<SWidget> Widget;
	FGeometry Geometry;
};
class FArrangedChildren {
public:
	explicit FArrangedChildren(EVisibility InVisibilityFilter);
	int32 Num() const;
	const FArrangedWidget& operator[](int32 Index) const;
};

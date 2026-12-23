// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "Layout/Geometry.h"
class FArrangedChildren;
class SWidget {
public:
	void SlatePrepass(float InLayoutScaleMultiplier);
	void ArrangeChildren(const FGeometry& AllottedGeometry, FArrangedChildren& ArrangedChildren) const;
};

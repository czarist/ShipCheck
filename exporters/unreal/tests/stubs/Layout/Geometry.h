// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "Math/Vector2D.h"
struct FSlateLayoutTransform {};
struct FGeometry {
	static FGeometry MakeRoot(const FVector2f& LocalSize, const FSlateLayoutTransform& LayoutTransform);
	FVector2f GetAbsolutePosition() const;
	FVector2f GetAbsoluteSize() const;
};

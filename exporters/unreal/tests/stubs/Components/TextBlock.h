// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "Components/Widget.h"
#include "Fonts/SlateFontInfo.h"
#include "Styling/SlateColor.h"
class UTextBlock : public UWidget {
public:
	FSlateColor GetColorAndOpacity() const;
	const FSlateFontInfo& GetFont() const;
};

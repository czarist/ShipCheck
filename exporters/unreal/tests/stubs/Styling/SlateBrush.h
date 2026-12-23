// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "UObject/Object.h"
namespace ESlateBrushDrawType {
enum Type { NoDrawType, Box, Image };
}
struct FSlateBrush {
	ESlateBrushDrawType::Type DrawAs;
	UObject* GetResourceObject() const;
};

// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "InputCoreTypes.h"
struct FKeyEvent {
	FKey GetKey() const;
	int32 GetUserIndex() const;
	bool IsRepeat() const;
};
struct FAnalogInputEvent : FKeyEvent {
	float GetAnalogValue() const;
};
struct FPointerEvent {
	FKey GetEffectingButton() const;
};

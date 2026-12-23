#include "ShipCheckInputProcessor.h"
#include "Input/Events.h"

#if SHIPCHECK_CAPTURE

#include "InputCoreTypes.h"
#include "Plain/Recorder.h"
#include "ShipCheckBus.h"

FShipCheckInputProcessor::FShipCheckInputProcessor(shipcheck::exporters::seam::Recorder* InRecorder) : Recorder(InRecorder)
{
}

void FShipCheckInputProcessor::Tick(const float DeltaTime, FSlateApplication& SlateApp, TSharedRef<ICursor> Cursor)
{
	(void)DeltaTime;
	(void)SlateApp;
	(void)Cursor;
}

void FShipCheckInputProcessor::Key(const FKey& Pressed, int32 User, bool bDown)
{
	const int Pad = Pressed.IsGamepadKey() ? static_cast<int>(User) : -1;
	Recorder->RawKey(ShipCheckBus::NowMicros(), std::string(TCHAR_TO_UTF8(*Pressed.GetFName().ToString())), Pad, bDown);
}

bool FShipCheckInputProcessor::HandleKeyDownEvent(FSlateApplication& SlateApp, const FKeyEvent& InKeyEvent)
{
	(void)SlateApp;
	if (!InKeyEvent.IsRepeat())
	{
		Key(InKeyEvent.GetKey(), InKeyEvent.GetUserIndex(), true);
	}
	return false;
}

bool FShipCheckInputProcessor::HandleKeyUpEvent(FSlateApplication& SlateApp, const FKeyEvent& InKeyEvent)
{
	(void)SlateApp;
	Key(InKeyEvent.GetKey(), InKeyEvent.GetUserIndex(), false);
	return false;
}

bool FShipCheckInputProcessor::HandleAnalogInputEvent(FSlateApplication& SlateApp, const FAnalogInputEvent& InAnalogInputEvent)
{
	(void)SlateApp;
	const FKey Axis = InAnalogInputEvent.GetKey();
	const int Pad = Axis.IsGamepadKey() ? static_cast<int>(InAnalogInputEvent.GetUserIndex()) : -1;
	Recorder->RawAxis(ShipCheckBus::NowMicros(), std::string(TCHAR_TO_UTF8(*Axis.GetFName().ToString())), Pad, static_cast<double>(InAnalogInputEvent.GetAnalogValue()));
	return false;
}

bool FShipCheckInputProcessor::HandleMouseButtonDownEvent(FSlateApplication& SlateApp, const FPointerEvent& MouseEvent)
{
	(void)SlateApp;
	Key(MouseEvent.GetEffectingButton(), 0, true);
	return false;
}

bool FShipCheckInputProcessor::HandleMouseButtonUpEvent(FSlateApplication& SlateApp, const FPointerEvent& MouseEvent)
{
	(void)SlateApp;
	Key(MouseEvent.GetEffectingButton(), 0, false);
	return false;
}

#endif
